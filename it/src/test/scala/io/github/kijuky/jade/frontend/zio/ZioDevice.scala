package io.github.kijuky.jade.frontend.zio

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.frontend.Device
import io.github.kijuky.jade.zio.Behaviour
import io.github.kijuky.jade.zio.EchoProvider
import io.github.kijuky.jade.zio.ZioAgent
import io.github.kijuky.jade.zio.ZioFrontEndServing
import io.github.kijuky.jade.zio.ZioFrontEnds
import io.github.kijuky.jade.zio.ZioHttpFrontEnds
import io.github.kijuky.jade.zio.ZioPlatform
import io.github.kijuky.jade.zio.ZioTesting
import zio.Exit
import zio.Scope
import zio.ZEnvironment
import zio.ZIO

import java.util.concurrent.LinkedBlockingQueue

/** FrontEnd になった、ZIO のコンテナーです。 */
final class ZioDevice private (platform: ZioPlatform, stop: () => Unit)
    extends Device(platform.containerName, platform.agentId) {

  override def echo(localName: String): Unit =
    spawn(localName, ZioTesting.echo("zio"))

  private def spawn(localName: String, agent: ZioAgent): Unit = {
    ZioTesting.run(platform.spawn(LocalName(localName), agent))
    ()
  }

  override def ask(asker: String, to: String): String =
    ZioTesting.run(ZioTesting.asks(platform, asker, id(to))).getOrElse("none")

  override def listen(
      localName: String,
      topic: AgentId
  ): LinkedBlockingQueue[String] = {
    val got = LinkedBlockingQueue[String]()
    spawn(
      localName,
      ZioAgent(context => {
        context.register(topic) *> ZIO.succeed(got.put("ready")) *>
          Behaviour.cyclic(
            context
              .receive
              .flatMap(message => ZIO.succeed(got.put(message.content)))
          )
      })
    )
    got
  }

  override def close(): Unit = stop()
}

object ZioDevice {

  val kind: Device.Kind =
    Device.Kind(
      "zio",
      classOf[EchoProvider],
      (leader, options, security) => {
        val (platform, stop) =
          opened(ZioPlatform.frontEnd(leader, options, security))
        ZioDevice(platform, stop)
      },
      serving(ZioFrontEnds),
      serving(ZioHttpFrontEnds)
    )

  private def serving(
      kind: ZioFrontEndServing
  )(main: Port, at: Port, security: Security): Device.Serving = {
    val (made, stop) =
      opened(
        kind.serve(Endpoint.loopback(main), Endpoint.loopback(at), security)
      )
    Device.Serving(made.port, stop)
  }

  // テストの途中で閉じられるように、Scope を手で持ちます
  private def opened[A](
      start: ZIO[Scope, Throwable, A]
  ): (A, () => Unit) =
    ZioTesting.run(for {
      scope <- Scope.make
      made <- start.provideEnvironment(ZEnvironment(scope))
    } yield (made, () => ZioTesting.run(scope.close(Exit.unit))))
}
