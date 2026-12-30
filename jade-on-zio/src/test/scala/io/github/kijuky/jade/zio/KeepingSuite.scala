package io.github.kijuky.jade.zio

import io.github.kijuky.jade.common.delivery.Retention
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.common.model.Performative
import io.github.kijuky.jade.common.model.PlatformName
import zio.Duration
import zio.Queue
import zio.Scope
import zio.ZIO

import java.nio.file.Files
import java.nio.file.Path

/** 届かなかったメッセージを残して、送り直します。 */
class KeepingSuite extends munit.FunSuite {
  private val within = Retention.Within(Duration.fromSeconds(60))

  private def platform(
      file: Path,
      retention: Retention
  ): ZIO[Scope, Throwable, ZioPlatform] =
    ZioPlatform
      .local(PlatformName("zio"))
      .tap(_.keepMessages(file, Duration.fromSeconds(600))(_ => retention))

  private def send(from: ZioPlatform, got: Queue[AclMessage]) = {
    val late = from.agentId(LocalName("late"))
    val message = AclMessage(Performative.Inform, Seq(late), "hello")
    from.spawn(
      LocalName("sender"),
      ZioAgent(context => {
        context.send(message) *> context.receive.flatMap(got.offer).unit
      })
    )
  }

  private def received(on: ZioPlatform) =
    for {
      got <- Queue.unbounded[AclMessage]
      _ <- on.spawn(LocalName("late"), ZioTesting.recorder(got))
      message <- got.take
    } yield message.content

  test("宛先のエージェントが起動すると届く。起動し直した後でも届く") {
    val file = Files.createTempDirectory("kept").resolve("messages")
    val kept =
      ZioTesting.run(for {
        zio <- platform(file, within)
        failures <- Queue.unbounded[AclMessage]
        _ <- send(zio, failures)
        _ <-
          ZIO
            .attemptBlocking(Files.readAllLines(file).size)
            .repeatUntil(_ > 1)
        size <- failures.size
      } yield size)
    assertEquals(kept, 0)
    val content = ZioTesting.run(platform(file, within).flatMap(received))
    assertEquals(content, "hello")
  }

  test("残さないものは、これまでどおり送信者に通知する") {
    val file = Files.createTempDirectory("kept").resolve("messages")
    val failure =
      ZioTesting.run(for {
        zio <- platform(file, Retention.Discard)
        failures <- Queue.unbounded[AclMessage]
        _ <- send(zio, failures)
        failure <- failures.take
      } yield failure.performative)
    assertEquals(failure, Performative.Failure)
  }
}
