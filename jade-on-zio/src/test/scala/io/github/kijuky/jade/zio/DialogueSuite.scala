package io.github.kijuky.jade.zio

import io.github.kijuky.jade.common.dialogue.Dialogue
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.common.model.MessageTemplate
import io.github.kijuky.jade.common.model.Performative
import io.github.kijuky.jade.common.model.PlatformName
import zio.Promise
import zio.Task
import zio.ZIO

import java.time.Instant

class DialogueSuite extends munit.FunSuite {

  /** `talk` を動かすエージェントに `content` の INFORM を送り、対話の結果を返します。 */
  private def result[A](content: String)(talk: Dialogue[Task, A]): A =
    ZioTesting.run(for {
      platform <- ZioPlatform.local(PlatformName("test"))
      got <- Promise.make[Nothing, A]
      agent = ZioAgent(context => context.run(talk).flatMap(got.succeed))
      id <- platform.spawn(LocalName("a"), agent)
      _ <- platform.send(AclMessage(Performative.Inform, Seq(id), content))
      result <- got.await
    } yield result)

  test("期限を過ぎると None で続き、届いていないものは、後で受け取れる") {
    val requests = MessageTemplate.performative(Performative.Request)
    val got =
      result("hello")(for {
        expired <- Dialogue.receive[Task](requests, Some(Instant.EPOCH))
        message <- Dialogue.receive[Task](MessageTemplate.any)
      } yield (expired, message.content))

    assertEquals(got, (None, "hello"))
  }

  test("fork で始めた対話が失敗しても、ほかの対話は続く") {
    val broken =
      Dialogue.perform[Task, Any](ZIO.die(IllegalStateException("broken")))
    val got =
      result("go on")(for {
        _ <- Dialogue.fork(broken)
        message <- Dialogue.receive[Task](MessageTemplate.any)
      } yield message.content)

    assertEquals(got, "go on")
  }
}
