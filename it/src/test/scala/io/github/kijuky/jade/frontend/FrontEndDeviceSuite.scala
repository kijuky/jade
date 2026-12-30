package io.github.kijuky.jade.frontend

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.FrontEndOptions
import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.common.model.Performative
import io.github.kijuky.jade.common.model.PlatformName
import io.github.kijuky.jade.common.model.Topic
import io.github.kijuky.jade.frontend.zio.ZioDevice
import io.github.kijuky.jade.pekko.PekkoAgent
import io.github.kijuky.jade.pekko.PekkoPlatform
import io.github.kijuky.jade.pekko.TestClock.given
import io.github.kijuky.jade.pekko.cluster.ContainerTools
import io.github.kijuky.jade.pekko.interop.JadeOutput
import io.github.kijuky.jade.pekko.security.TestCertificates
import org.apache.pekko.actor.typed.scaladsl.Behaviors

import java.time.Duration
import java.util.concurrent.TimeUnit
import scala.concurrent.duration.*
import scala.util.Try
import scala.util.Using

/** Pekko と ZIO の FrontEnd が、こちらの作る BackEnd から参加し、BackEnd が無くなってもつなぎ直します。 */
class FrontEndDeviceSuite extends JadeOutput {
  override val munitTimeout: FiniteDuration = 120.seconds

  private val kinds = Seq(Device.pekko, ZioDevice.kind)
  private val options =
    FrontEndOptions.default.copy(retry = Duration.ofMillis(500))

  private def withMain(body: PekkoPlatform => Unit): Unit = {
    Using.resource(
      ContainerTools.await(
        PekkoPlatform.main(PlatformName("net"), port = Port.Any)
      )
    )(main => {
      ContainerTools.await(
        main.spawn(LocalName("main-echo"), ContainerTools.echo)
      )
      body(main)
    })
  }

  // エンドポイントは、もう一方のランタイムのものを使います
  kinds.zip(kinds.reverse).foreach((kind, other) => {
    test(s"${other.name} のエンドポイントに、${kind.name} の FrontEnd がつなぎ直す") {
      withMain(main => {
        val port = ContainerTools.joinPort(main)
        val first = other.endpoint(port, Port.Any, Security.none)
        Using.resource(
          kind.open(Endpoint.loopback(first.port), options, Security.none)
        )(device => {
          device.echo("echo")
          // 外からは、BackEnd の居るコンテナーのアドレスに届きます
          assert(device.id("echo").addresses.nonEmpty)
          val got = device.listen("listener", Topic("news"))
          def next(): String = String.valueOf(got.poll(30, TimeUnit.SECONDS))
          def publish(content: String): Unit = {
            val news =
              AclMessage(Performative.Inform, Seq(Topic("news")), content)
            val publisher =
              PekkoAgent(context => {
                context.send(news)
                Behaviors.stopped
              })
            ContainerTools
              .await(main.spawn(LocalName(s"publisher-$content"), publisher))
            ()
          }
          assertEquals(next(), "ready")
          publish("one")
          assertEquals(next(), "one")
          assertEquals(
            ContainerTools.pekkoAsks(main, "asker1", "echo").take(3),
            kind.name.take(3)
          )
          // エンドポイントごと無くなると、BackEnd を作り直させて、エージェントを通知し直します
          first.close()
          Using.resource(other.endpoint(port, first.port, Security.none))(_ => {
            assertEquals(
              device.ask("asker2", "main-echo").takeWhile(_ != ':'),
              "pekko"
            )
            // 通知し直すまでは、メインコンテナーから見えません
            val answers =
              Iterator
                .from(1)
                .take(50)
                .map(turn => {
                  TimeUnit.MILLISECONDS.sleep(200)
                  ContainerTools.pekkoAsks(main, s"again-$turn", "echo")
                })
            assert(answers.exists(_.startsWith(kind.name)))
            publish("two")
            assertEquals(next(), "two")
          })
        })
      })
    }

    test(s"${kind.name} の FrontEnd が、TLS でつなぎ、待っても戻らなければ終わる") {
      val file = TestCertificates.keyStore
      val security = Security(None, Some(TestCertificates.context(file)), true)
      withMain(main => {
        val port = ContainerTools.joinPort(main)
        val serving = other.endpoint(port, Port.Any, security)
        val patience = options.copy(maxDisconnection = Duration.ofSeconds(2))
        Using.resource(
          kind.open(Endpoint.loopback(serving.port), patience, security)
        )(device => {
          assertEquals(
            device.ask("asker", "main-echo").takeWhile(_ != ':'),
            "pekko"
          )
          serving.close()
          assert(Try(device.echo("late")).isFailure)
        })
      })
    }
  })
}
