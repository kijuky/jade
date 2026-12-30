package io.github.kijuky.jade.common.dialogue

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.ConversationId
import io.github.kijuky.jade.common.model.MessageTemplate
import io.github.kijuky.jade.common.model.Performative

import scala.collection.mutable
import scala.util.Success
import scala.util.Try

class SubscriptionSuite extends munit.FunSuite {
  private val reader = AgentId("reader@test")
  private val writer = AgentId("writer@test")
  private val conversation = ConversationId("news-1")
  private val subscription =
    AclMessage(Performative.Subscribe, Seq(writer), "news")
      .copy(conversationId = conversation)

  /** `reader` が購読していて、`writer` が受け付けている場面です。通知の `last` でやめます。 */
  private class Scene(answer: Performative) {
    val talks: Talks = Talks()
    val admitted: mutable.Buffer[AclMessage] = mutable.Buffer.empty
    val left: mutable.Buffer[String] = mutable.Buffer.empty
    val notices: mutable.Buffer[String] = mutable.Buffer.empty
    val ended: mutable.Buffer[Option[Performative]] = mutable.Buffer.empty

    private val publisher =
      new Publisher[Try] {
        override def admit(subscription: AclMessage): Try[AclMessage] = {
          admitted.append(subscription)
          Success(subscription.reply(answer))
        }

        override def ended(subscription: AclMessage): Try[Unit] =
          Try(left.append(subscription.content)).map(_ => ())
      }

    talks.start(
      writer,
      Subscription.respond[Try](
        MessageTemplate.performative(Performative.Subscribe)
      )(publisher)
    )(_ => ())
    talks.start(
      reader,
      Subscription.follow[Try](subscription)(notice => {
        notices.append(notice.content)
        Success(notice.content != "last")
      })
    )(refused => ended.append(refused.map(_.performative)))
    talks.settle()

    def publish(contents: String*): Unit = {
      val messages =
        contents.flatMap(content => {
          admitted.map(_.reply(Performative.Inform, content))
        })
      talks.start(writer, Dialogue.sendAll[Try](messages))(_ => ())
      talks.settle()
    }
  }

  test("通知を受け取り続け、false を返すと、取り消しを伝えてやめる") {
    val scene = Scene(Performative.Agree)
    scene.publish("a")
    scene.publish("b", "last", "c")

    assertEquals(scene.notices.toSeq, Seq("a", "b", "last"))
    assertEquals(scene.ended.toSeq, Seq(None))
    assertEquals(scene.left.toSeq, Seq("news"))
  }

  test("通知を待つあいだに、自分に送ったメッセージでやめる") {
    val scene = Scene(Performative.Agree)
    val stop =
      Subscription.stop(conversation).copy(receivers = Seq(reader))
    scene.talks.start(reader, Dialogue.send[Try](stop))(_ => ())
    scene.talks.settle()

    assertEquals(scene.ended.toSeq, Seq(None))
    assertEquals(scene.left.toSeq, Seq("news"))
  }

  test("断られると、その返信で終わる") {
    val scene = Scene(Performative.Refuse)

    assertEquals(scene.ended.toSeq, Seq(Some(Performative.Refuse)))
  }
}
