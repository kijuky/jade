package io.github.kijuky.jade.common.dialogue

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId

import java.time.Instant
import scala.annotation.tailrec
import scala.collection.mutable
import scala.util.Try

/** 対話を、時計も通信も無しに、1 つのスレッドで動かします。処理の型は `Try` です。
  *
  * 送ったメッセージは、宛先が `agents` に居れば届き、居なければ無くなります。
  * 動かせるものが無くなると、いちばん早い期限まで時計を進めます。
  */
private[dialogue] final class Talks {
  private case class Waiting(owner: String, rest: Dialogue[Try, Any])

  private val boxes = mutable.Map.empty[String, Vector[AclMessage]]
  private val waiting = mutable.Queue.empty[Waiting]
  private val ids = Iterator.from(1)
  private val times = mutable.ArrayDeque(Talks.Start)

  /** 送られたメッセージです。 */
  val sent: mutable.Buffer[AclMessage] = mutable.Buffer.empty

  /** 失敗した対話の理由です。 */
  val failures: mutable.Buffer[Throwable] = mutable.Buffer.empty

  def now: Instant =
    times.last

  /** `owner` の対話を始め、動ける所まで進めます。終わったら `done` を呼びます。 */
  def start[A](owner: AgentId, dialogue: Dialogue[Try, A])(
      done: A => Unit
  ): Unit = {
    boxes.getOrElseUpdate(owner.name, Vector.empty)
    step(owner.name, dialogue.map(done))
  }

  /** 待っている対話が、もう進まなくなるまで動かします。 */
  @tailrec
  def settle(): Unit = {
    val moved = waiting.dequeueAll(ready)
    moved.foreach({ case Waiting(owner, rest) => resume(owner, rest) })
    if (moved.nonEmpty) settle()
    else {
      val next = waiting.flatMap(deadline).minOption
      next.foreach(times.append)
      if (next.nonEmpty) settle()
    }
  }

  private def deadline(waiting: Waiting): Option[Instant] =
    waiting.rest match {
      case Dialogue.Receive(_, until, _) => until
      case _                             => None
    }

  // 取り出してから動かすまでのあいだに、別の対話が受け取ることもあります
  private def ready(waiting: Waiting): Boolean =
    waiting.rest match {
      case Dialogue.Receive(template, until, _) =>
        boxes(waiting.owner).exists(template.matches) ||
        until.exists(!_.isAfter(now))
      case _ => true
    }

  private def resume(owner: String, rest: Dialogue[Try, Any]): Unit =
    rest match {
      case Dialogue.Receive(template, until, next) =>
        val at = boxes(owner).indexWhere(template.matches)
        if (at >= 0) {
          val message = boxes(owner)(at)
          boxes.update(owner, boxes(owner).patch(at, Nil, 1))
          step(owner, next(Some(message)))
        } else if (until.exists(!_.isAfter(now))) step(owner, next(None))
        else waiting.enqueue(Waiting(owner, rest))
      case other => step(owner, other)
    }

  @tailrec
  private def step(owner: String, dialogue: Dialogue[Try, Any]): Unit =
    dialogue match {
      case Dialogue.Done(_)             => ()
      case Dialogue.Failed(reason)      => failures.append(reason)
      case Dialogue.Send(message, next) =>
        deliver(message.copy(sender = Some(AgentId(owner))))
        step(owner, next())
      case rest: Dialogue.Receive[Try, Any] =>
        waiting.enqueue(Waiting(owner, rest))
      case Dialogue.Perform(work, next) => step(owner, next(work()))
      case Dialogue.Stamp(next)         =>
        step(owner, next(ids.next().toString, now))
      case Dialogue.Fork(child, next) =>
        waiting.enqueue(Waiting(owner, child()))
        step(owner, next())
    }

  private def deliver(message: AclMessage): Unit = {
    sent.append(message)
    message.receivers.foreach(to => {
      boxes.updateWith(to.name)(_.map(_ :+ message))
    })
  }
}

private[dialogue] object Talks {
  val Start: Instant = Instant.parse("2026-12-30T00:00:00Z")
}
