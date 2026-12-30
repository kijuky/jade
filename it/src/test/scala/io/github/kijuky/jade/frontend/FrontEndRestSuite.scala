package io.github.kijuky.jade.frontend

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.FrontEndOptions
import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.common.model.ClassName
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.frontend.zio.ZioDevice
import io.github.kijuky.jade.pekko.PekkoPlatform
import io.github.kijuky.jade.pekko.cluster.ContainerTools
import io.github.kijuky.jade.pekko.cluster.CuttableRelay
import io.github.kijuky.jade.pekko.cluster.JadeTools
import io.github.kijuky.jade.pekko.interop.JadeProcesses
import io.github.kijuky.jade.pekko.interop.agents.JadeSeldomAgent
import io.github.kijuky.jade.pekko.jicp.frontend.FrontEndTools

import java.time.Duration
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.duration.*
import scala.util.Using

/** FrontEnd が、使っていない接続を閉じて休み、次に送るときに戻ります。その間のメッセージは、BackEnd が取っておきます。 */
class FrontEndRestSuite extends FrontEndTools {

  private given ExecutionContext = ExecutionContext.global

  private val kinds = Seq(Device.pekko, ZioDevice.kind)
  private val options =
    FrontEndOptions.default
      .copy(
        retry = Duration.ofMillis(500),
        dropDown = Some(Duration.ofSeconds(1))
      )

  private def awaitRest(relay: CuttableRelay): Unit =
    assert(
      Iterator
        .fill(200)({
          TimeUnit.MILLISECONDS.sleep(100)
          relay.open
        })
        .contains(0),
      "still connected"
    )

  // 休んでいる間に `asking` で尋ねると、FrontEnd が次に送るまで、返事がありません
  private def restsAndReturns(
      kind: Device.Kind,
      relay: CuttableRelay,
      options: FrontEndOptions,
      home: String
  )(asking: () => String): Unit =
    Using.resource(
      kind.open(Endpoint.loopback(relay.port), options, Security.none)
    )(device => {
      device.echo("rested")
      awaitRest(relay)
      val answer = Future(asking())
      TimeUnit.SECONDS.sleep(2)
      assert(!answer.isCompleted)
      assertEquals(relay.open, 0)
      assertNotEquals(device.ask("waker", home), "none")
      assertEquals(
        Await.result(answer, 20.seconds).takeWhile(_ != ':'),
        kind.name
      )
    })

  kinds.zip(kinds.reverse).foreach((kind, other) => {
    test(s"${kind.name} の FrontEnd が、JADE の BEManagementService で休む") {
      val port = ContainerTools.freePort
      val main = JadeTools.managingMain(port)
      val managed =
        options.copy(mediatorClass =
          ClassName("jade.imtp.leap.nio.NIOBEDispatcher")
        )
      Using.resource(CuttableRelay(port))(relay => {
        restsAndReturns(kind, relay, managed, "jade-echo")(() => {
          JadeTools.jadeAsks(main, "asker", "rested").getOrElse("none")
        })
      })
      main.getPlatformController.kill()
    }

    test(s"${kind.name} の FrontEnd が、${other.name} のエンドポイントで休む") {
      withRelayed(other)((main, relay, _) => {
        ContainerTools
          .await(main.spawn(LocalName("main-echo"), ContainerTools.echo))
        restsAndReturns(kind, relay, options, "main-echo")(() => {
          ContainerTools.pekkoAsks(main, "asker", "rested")
        })
      })
    }

    test(s"MicroBoot の FrontEnd が、${kind.name} のエンドポイントで休む") {
      withRelayed(kind)((main, relay, got) => {
        val seldom = s"seldom:${classOf[JadeSeldomAgent].getName}"
        val front =
          microBoot(
            relay.port,
            Seq("-drop-down-time", "1000", "-agents", seldom)
          )
        Using.resource(JadeProcesses.jadeResource(front))(_ => {
          awaitContent(got, "tick")
          awaitRest(relay)
          assertEquals(
            ContainerTools.pekkoAsks(main, "asker", "seldom"),
            "seldom:こんにちは"
          )
        })
      })
    }
  })

  private def withRelayed(kind: Device.Kind)(
      body: (PekkoPlatform, CuttableRelay, LinkedBlockingQueue[String]) => Unit
  ): Unit =
    withJudge((main, got) => {
      Using.resource(
        kind.endpoint(ContainerTools.joinPort(main), Port.Any, Security.none)
      )(serving => {
        Using.resource(CuttableRelay(serving.port))(body(main, _, got))
      })
    })
}
