package io.github.kijuky.jade.pekko

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.MessageTemplate
import io.github.kijuky.jade.common.model.Performative
import org.apache.pekko.actor.typed.ActorRef
import org.apache.pekko.actor.typed.ActorSystem
import org.apache.pekko.actor.typed.Behavior
import org.apache.pekko.actor.typed.scaladsl.Behaviors

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import scala.concurrent.Await
import scala.concurrent.duration.*

class InboxSuite extends munit.FunSuite {
  private val requests = MessageTemplate.performative(Performative.Request)

  private def message(performative: Performative, content: String) =
    AclMessage(performative, Nil, content)

  /** `agent` を動かして `messages` を順に送り、`agent` が残した最初の `count` 個を返します。 */
  private def heard(count: Int, messages: AclMessage*)(
      agent: (Inbox, String => Unit) => Behavior[AclMessage]
  ): Seq[String] = {
    val got = LinkedBlockingQueue[String]()
    val system =
      ActorSystem(Inbox.open(inbox => agent(inbox, got.put)), "inbox")
    try {
      messages.foreach(tell(system, _))
      Seq.fill(count)(Option(got.poll(10, TimeUnit.SECONDS))).flatten
    } finally {
      system.terminate()
      Await.ready(system.whenTerminated, 10.seconds)
    }
  }

  private def tell(agent: ActorRef[AclMessage], message: AclMessage): Unit = {
    agent ! message
  }

  test("条件に合うメッセージだけを先に受け取り、ほかは届いた順に残す") {
    val got =
      heard(
        3,
        message(Performative.Inform, "a"),
        message(Performative.Request, "b"),
        message(Performative.Inform, "c")
      )((inbox, put) => {
        def rest: Behavior[AclMessage] =
          inbox.receive(MessageTemplate.any)(message => {
            put(message.content)
            rest
          })
        inbox.receive(requests)(message => {
          put(message.content)
          rest
        })
      })
    assertEquals(got, Seq("b", "a", "c"))
  }

  test("時間内に届かなければ None で、届いていたメッセージは残る") {
    val got =
      heard(2, message(Performative.Inform, "a"))((inbox, put) => {
        inbox.receive(requests, 50.millis)(found => {
          put(s"$found ${inbox.size}")
          put(inbox.poll(MessageTemplate.any).fold("")(_.content))
          Behaviors.stopped
        })
      })
    assertEquals(got, Seq("None 1", "a"))
  }

  test("間に合ったときの時間切れの合図は、メッセージとして渡さない") {
    val got =
      heard(2, message(Performative.Request, "a"))((inbox, put) => {
        inbox.receive(requests, 200.millis)(found => {
          put(found.fold("none")(_.content))
          inbox.receive(MessageTemplate.any, 500.millis)(left => {
            put(left.fold("none")(_.content))
            Behaviors.stopped
          })
        })
      })
    assertEquals(got, Seq("a", "none"))
  }

  test("溜まったメッセージが多くても、続けて受け取れる") {
    val count = 100_000
    val messages =
      Seq.tabulate(count)(n => {
        message(Performative.Inform, n.toString)
      }) :+ message(Performative.Request, "go")
    val got =
      heard(1, messages*)((inbox, put) => {
        def rest(left: Int): Behavior[AclMessage] =
          if (left == 0) {
            put("done")
            Behaviors.stopped
          } else inbox.receive(MessageTemplate.any)(_ => rest(left - 1))
        inbox.receive(requests)(_ => rest(count))
      })
    assertEquals(got, Seq("done"))
  }
}
