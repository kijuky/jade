package io.github.kijuky.jade.frontend

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.FrontEndOptions
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.frontend.zio.ZioDevice
import io.github.kijuky.jade.pekko.cluster.ContainerTools
import io.github.kijuky.jade.pekko.cluster.CuttableRelay
import io.github.kijuky.jade.pekko.cluster.JadeTools
import io.github.kijuky.jade.pekko.interop.JadeOutput
import io.github.kijuky.jade.pekko.interop.agents.JadeAdminAgent

import java.time.Duration
import scala.concurrent.Await
import scala.concurrent.Promise
import scala.concurrent.duration.*
import scala.util.Using

/** 待ち受けをしない Pekko と ZIO のコンテナーが、JADE に BackEnd を作らせて参加します。 */
class FrontEndJadeSuite extends JadeOutput {
  override val munitTimeout: FiniteDuration = 120.seconds

  private val kinds = Seq(Device.pekko, ZioDevice.kind)
  private val options =
    FrontEndOptions.default.copy(retry = Duration.ofMillis(500))

  kinds.foreach(kind => {
    test(s"JADE のメインコンテナーに、${kind.name} の FrontEnd が参加する") {
      val port = ContainerTools.freePort
      val main = JadeTools.echoMain(port)
      Using.resource(CuttableRelay(port))(relay => {
        Using.resource(
          kind.open(Endpoint.loopback(relay.port), options, Security.none)
        )(device => {
          val echo = s"${kind.name}-echo"
          def bothWays(turn: String): Seq[String] =
            Seq(
              JadeTools.jadeAsks(main, s"jade-$turn", echo).getOrElse("none"),
              device.ask(s"device-$turn", "jade-echo")
            )
          device.echo(echo)
          assertEquals(bothWays("first").map(_.takeWhile(_ != ':')), both(kind))
          // 切れても、JADE の BackEnd につなぎ直します
          relay.cut()
          assertEquals(bothWays("again").map(_.takeWhile(_ != ':')), both(kind))
          val report = Promise[String]()
          val admin =
            JadeAdminAgent(device.container, echo, kind.provider, report)
          main.acceptNewAgent("admin", admin).start()
          assertEquals(
            Await.result(report.future, 60.seconds),
            s"suspended=true,${kind.name}:hi created=INFORM,made:hi,FAILURE " +
              "killed=INFORM,true exited=INFORM,true"
          )
        })
      })
      main.getPlatformController.kill()
    }
  })

  private def both(kind: Device.Kind) = Seq(kind.name, "jade")
}
