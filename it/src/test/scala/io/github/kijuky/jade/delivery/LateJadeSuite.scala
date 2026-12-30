package io.github.kijuky.jade.delivery

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.delivery.Retention
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.common.model.Performative
import io.github.kijuky.jade.common.model.PlatformName
import io.github.kijuky.jade.pekko.PekkoAgent
import io.github.kijuky.jade.pekko.PekkoPlatform
import io.github.kijuky.jade.pekko.TestClock.given
import io.github.kijuky.jade.pekko.cluster.ContainerTools
import io.github.kijuky.jade.pekko.interop.JadeEchoAgent
import io.github.kijuky.jade.pekko.interop.JadeProcesses
import io.github.kijuky.jade.zio.ZioAgent
import io.github.kijuky.jade.zio.ZioPlatform
import io.github.kijuky.jade.zio.ZioTesting
import org.apache.pekko.actor.typed.scaladsl.Behaviors
import zio.Duration as ZioDuration
import zio.Queue
import zio.ZIO

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import scala.concurrent.duration.*
import scala.util.Using

/** まだ居ない JADE のエージェントに送ったメッセージを残し、JADE のコンテナーが参加してエージェントが起動すると届けます。 */
class LateJadeSuite extends munit.FunSuite {
  override val munitTimeout: FiniteDuration = 90.seconds

  private def file: Path = Files.createTempDirectory("kept").resolve("messages")

  private def jade(main: Port): AutoCloseable =
    JadeProcesses.jadeResource(
      JadeProcesses
        .startJadeContainer(main, s"late:${classOf[JadeEchoAgent].getName}")
    )

  test("Pekko のメインコンテナーが残して届ける") {
    Using.resource(
      ContainerTools.await(
        PekkoPlatform.main(PlatformName("net"), port = Port.Any)
      )
    )(main => {
      ContainerTools.await(
        main.keepMessages(file, 2.seconds)(_ => Retention.Forever)
      )
      val got = LinkedBlockingQueue[String]()
      val late = main.agentId(LocalName("late"))
      val sender =
        PekkoAgent(context => {
          context.send(AclMessage(Performative.Request, Seq(late), "hello"))
          Behaviors.receiveMessage[AclMessage](reply => {
            got.put(reply.content)
            Behaviors.same
          })
        })
      ContainerTools.await(main.spawn(LocalName("sender"), sender))
      Using.resource(jade(ContainerTools.joinPort(main)))(_ => {
        assertEquals(got.poll(60, TimeUnit.SECONDS), "jade:hello")
      })
    })
  }

  test("ZIO のメインコンテナーが残して届ける") {
    val any = Endpoint.loopback(Port.Any)
    val content =
      ZioTesting.run(ZioDuration.fromSeconds(80))(for {
        main <- ZioPlatform.main(PlatformName("net"), any, any)
        _ <-
          main.keepMessages(file, ZioDuration.fromSeconds(2))(_ => {
            Retention.Forever
          })
        got <- Queue.unbounded[AclMessage]
        late = main.agentId(LocalName("late"))
        _ <-
          main.spawn(
            LocalName("sender"),
            ZioAgent(context => {
              context.send(
                AclMessage(Performative.Request, Seq(late), "hello")
              ) *> context.receive.flatMap(got.offer).unit
            })
          )
        port = main.containerPort.getOrElse(Port.Any)
        _ <- ZIO.fromAutoCloseable(ZIO.attemptBlocking(jade(port)))
        reply <- got.take
      } yield reply.content)
    assertEquals(content, "jade:hello")
  }
}
