package io.github.kijuky.jade.pekko

import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.dialogue.Dialogue
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.common.model.MessageTemplate
import io.github.kijuky.jade.common.model.Performative
import io.github.kijuky.jade.common.model.PlatformName
import io.github.kijuky.jade.pekko.TestClock.given

import java.time.Instant
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import scala.concurrent.Await
import scala.concurrent.Future
import scala.concurrent.duration.*
import scala.util.Using

class DialoguesSuite extends munit.FunSuite {
  private type Talk[A] = Dialogue[Future, A]

  private def on(performative: Performative): MessageTemplate =
    MessageTemplate.performative(performative)

  /** `talks` を動かすエージェントに `messages` を順に送り、最初の `count` 個の記録を返します。 */
  private def heard(count: Int, messages: AclMessage*)(
      talks: (String => Talk[Unit]) => Seq[Talk[Any]]
  ): Seq[String] = {
    val got = LinkedBlockingQueue[String]()
    val put: String => Talk[Unit] =
      content => Dialogue.perform(Future.successful(got.put(content)))
    val started = PekkoPlatform.start(PlatformName("test"), Port.Any)
    Using.resource(Await.result(started, 10.seconds))(platform => {
      val agent =
        PekkoAgent(context => Dialogues.run(context)(talks(put)*))
      val id =
        Await.result(platform.spawn(LocalName("a"), agent), 10.seconds)
      messages.foreach(message => {
        platform.router.route(message.copy(receivers = Seq(id)))
      })
      Seq.fill(count)(Option(got.poll(10, TimeUnit.SECONDS))).flatten
    })
  }

  private def message(performative: Performative, content: String) =
    AclMessage(performative, Nil, content)

  test("別々の対話が、待っているメッセージだけを受け取り、ほかは後の対話に残す") {
    def twice(performative: Performative)(
        put: String => Talk[Unit]
    ): Talk[Unit] =
      for {
        first <- Dialogue.receive[Future](on(performative))
        second <- Dialogue.receive[Future](on(performative))
        _ <- put(s"$performative ${first.content}${second.content}")
      } yield ()
    val got =
      heard(
        3,
        message(Performative.Inform, "a"),
        message(Performative.Cfp, "late"),
        message(Performative.Request, "b"),
        message(Performative.Inform, "c"),
        message(Performative.Request, "d")
      )(put => {
        Seq(
          twice(Performative.Inform)(put),
          twice(Performative.Request)(put)
            .andThen(Dialogue.receive[Future](on(Performative.Cfp)))
            .flatMap(cfp => put(cfp.content))
        )
      })
    assertEquals(got, Seq("Inform ac", "Request bd", "late"))
  }

  test("期限を過ぎると None で続き、過ぎている期限でも、届いているものは受け取る") {
    val got =
      heard(1)(put => {
        Seq(
          Dialogue
            .receive[Future](MessageTemplate.any, Some(Instant.EPOCH))
            .flatMap(found => put(s"expired $found"))
        )
      })
    assertEquals(got, Seq("expired None"))
  }

  test("fork で始めた対話が失敗しても、ほかの対話は続く") {
    val got =
      heard(1, message(Performative.Inform, "go on"))(put => {
        val broken: Talk[Any] =
          Dialogue.perform(Future.failed(IllegalStateException("broken")))
        Seq(
          Dialogue
            .fork(broken)
            .andThen(Dialogue.receive[Future](MessageTemplate.any))
            .flatMap(message => put(message.content))
        )
      })
    assertEquals(got, Seq("go on"))
  }
}
