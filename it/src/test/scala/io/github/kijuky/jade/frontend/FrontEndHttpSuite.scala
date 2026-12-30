package io.github.kijuky.jade.frontend

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Host
import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.frontend.zio.ZioDevice
import io.github.kijuky.jade.pekko.HttpFrontEnds
import io.github.kijuky.jade.pekko.PekkoPlatform
import io.github.kijuky.jade.pekko.TestClock.given
import io.github.kijuky.jade.pekko.cluster.ContainerTools
import io.github.kijuky.jade.pekko.cluster.CuttableRelay
import io.github.kijuky.jade.pekko.interop.JadeProcesses
import io.github.kijuky.jade.pekko.jicp.frontend.FrontEndTools
import io.github.kijuky.jade.pekko.security.TestCertificates
import jade.imtp.leap.http.CertifiedDispatcher
import jade.imtp.leap.http.HTTPFEDispatcher

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import scala.util.Using

/** `jade.MicroBoot` の FrontEnd を、HTTP と HTTPS で受け付けます。 */
class FrontEndHttpSuite extends FrontEndTools {

  private def frontEnd(
      port: Port,
      dispatcher: Class[?],
      properties: Seq[String]
  ): AutoCloseable =
    JadeProcesses.jadeResource(
      microBoot(
        properties,
        port,
        Seq("-connection-manager", dispatcher.getName) ++ stateAgent
      )
    )

  private def asked(
      main: PekkoPlatform,
      got: LinkedBlockingQueue[String]
  ): Unit = {
    got.clear()
    awaitContent(got, "tick")
    askState(main)
    awaitContent(got, "state:hello")
  }

  Seq(Device.pekko, ZioDevice.kind).foreach(kind => {
    test(s"${kind.name} のエンドポイントで、FrontEnd が HTTP でつなぎ、切れても戻る") {
      withJudge((main, got) => {
        val port = ContainerTools.joinPort(main)
        val first = kind.http(port, Port.Any, Security.none)
        Using.resource(CuttableRelay(first.port))(relay => {
          Using.resource(
            frontEnd(relay.port, classOf[HTTPFEDispatcher], Nil)
          )(_ => {
            asked(main, got)
            relay.cut()
            TimeUnit.SECONDS.sleep(1)
            send(main, "stop", modify(main, "state", "suspended"))
            assertQuiet(got)
            send(main, "go", modify(main, "state", "active"))
            awaitContent(got, "tick")
            // エンドポイントごと無くなると、BackEnd を作り直させます
            first.close()
            Using.resource(kind.http(port, first.port, Security.none))(_ => {
              asked(main, got)
            })
          })
        })
      })
    }

    test(s"${kind.name} のエンドポイントに、FrontEnd が HTTPS でつなぐ") {
      val file = TestCertificates.keyStore
      val security = Security(None, Some(TestCertificates.context(file)), true)
      withJudge((main, got) => {
        Using.resource(
          kind.http(ContainerTools.joinPort(main), Port.Any, security)
        )(serving => {
          Using.resource(
            frontEnd(
              serving.port,
              classOf[CertifiedDispatcher],
              TestCertificates.jvmOptions(file)
            )
          )(_ => asked(main, got))
        })
      })
    }
  })

  test("ブラウザーからのリクエストは断る") {
    withJudge((main, _) => {
      Using.resource(
        Device.pekko
          .http(ContainerTools.joinPort(main), Port.Any, Security.none)
      )(serving => {
        val request =
          HttpRequest
            .newBuilder(URI.create(s"http://127.0.0.1:${serving.port}/jade"))
            .header("Origin", "http://example.com")
            .POST(HttpRequest.BodyPublishers.ofByteArray(Array[Byte](22, 0)))
            .build()
        val response =
          HttpClient
            .newHttpClient()
            .send(request, HttpResponse.BodyHandlers.discarding())
        assertEquals(response.statusCode, 403)
      })
    })
  }

  test("ほかのマシンから接続できるアドレスでは、証明書が無ければ待ち受けない") {
    val serving =
      HttpFrontEnds.serve(
        Endpoint.loopback(Port(1099)),
        Endpoint(Host("0.0.0.0"), Port.Any)
      )
    interceptMessage[IllegalArgumentException](
      "requirement failed: front ends over plain HTTP are accepted only on " +
        "this machine, not on 0.0.0.0; set security.containers to use HTTPS"
    )(ContainerTools.await(serving))
  }
}
