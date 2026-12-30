package io.github.kijuky.jade.pekko.local

import io.github.kijuky.jade.common.dialogue.Dialogue
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.MessageTemplate
import io.github.kijuky.jade.pekko.AgentContext
import org.apache.pekko.actor.Cancellable
import org.apache.pekko.actor.typed.Behavior
import org.apache.pekko.actor.typed.scaladsl.ActorContext
import org.apache.pekko.actor.typed.scaladsl.Behaviors

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import scala.annotation.tailrec
import scala.collection.mutable
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.duration.*
import scala.util.Try
import scala.util.control.NonFatal

/** 1 つのエージェントの対話を、並行に進めます。actor のスレッドだけで使います。 */
private[pekko] final class Conversing(
    agent: AgentContext,
    actor: ActorContext[AclMessage | Conversing.Wake],
    clock: Clock
) {
  // case class にすると、同じ条件で待つ別の対話と区別できません
  private final class Waiting(
      val template: MessageTemplate,
      val next: Option[AclMessage] => Dialogue[Future, Any],
      val forked: Boolean
  )

  private val kept = mutable.ArrayDeque.empty[AclMessage]
  private val waiting = mutable.LinkedHashMap.empty[Waiting, Cancellable]
  private val working = mutable.Set.empty[UUID]
  private val children = mutable.Queue.empty[() => Dialogue[Future, Any]]

  def start(
      dialogues: Seq[Dialogue[Future, Any]]
  ): Behavior[AclMessage | Conversing.Wake] = {
    dialogues.foreach(advance(false, _))
    goOn(Behaviors.receiveMessage(received))
  }

  private def received(
      message: AclMessage | Conversing.Wake
  ): Behavior[AclMessage | Conversing.Wake] = {
    message match {
      case Conversing.Wake(resume) => resume()
      case message: AclMessage     =>
        waiting
          .keysIterator
          .find(_.template.matches(message))
          .fold({ kept.append(message); () })(resume(_, Some(message)))
    }
    goOn(Behaviors.same)
  }

  // 待つものも、動いているものも無くなれば、エージェントは終わりです
  private def goOn(
      next: Behavior[AclMessage | Conversing.Wake]
  ): Behavior[AclMessage | Conversing.Wake] = {
    startChildren()
    if (waiting.isEmpty && working.isEmpty) Behaviors.stopped else next
  }

  @tailrec
  private def startChildren(): Unit =
    if (children.nonEmpty) {
      val child = children.dequeue()
      advance(true, Dialogue.unit.andThen(child()))
      startChildren()
    }

  /** 期限と行き違いになって、もう待っていなければ、何もしません。 */
  private def resume(waited: Waiting, message: Option[AclMessage]): Unit =
    waiting
      .remove(waited)
      .foreach(timer => {
        timer.cancel()
        advance(waited.forked, waited.next(message))
      })

  /** 失敗すると、エージェントごと失敗します。`forked` なら、その対話だけを終えます。 */
  private def advance(
      forked: Boolean,
      dialogue: => Dialogue[Future, Any]
  ): Unit =
    try {
      step(forked, dialogue)
    } catch {
      case NonFatal(reason) if forked =>
        actor.log.warn(s"a dialogue of ${agent.id.name} failed", reason)
    }

  @tailrec
  private def step(forked: Boolean, dialogue: Dialogue[Future, Any]): Unit =
    dialogue match {
      case Dialogue.Done(_)             => ()
      case Dialogue.Failed(reason)      => throw reason
      case Dialogue.Send(message, next) =>
        agent.send(message)
        step(forked, next())
      case Dialogue.Stamp(next) =>
        step(forked, next(UUID.randomUUID().toString, clock.instant()))
      case Dialogue.Fork(child, next) =>
        children.enqueue(child)
        step(forked, next())
      case Dialogue.Receive(template, until, next) =>
        val found = kept.removeFirst(template.matches)
        if (found.nonEmpty) step(forked, next(found))
        else waitFor(Waiting(template, next, forked), until)
      case Dialogue.Perform(work, next) => perform(forked, work, next)
    }

  private def waitFor(waited: Waiting, until: Option[Instant]): Unit = {
    val timer =
      until.fold(Cancellable.alreadyCancelled)(limit => {
        val left = Duration.between(clock.instant(), limit).toMillis
        wake(left.max(0).millis)(() => resume(waited, None))
      })
    waiting.put(waited, timer)
    ()
  }

  private def wake(delay: FiniteDuration)(resume: () => Unit): Cancellable =
    actor.scheduleOnce(delay, actor.self, Conversing.Wake(resume))

  private def perform[A](
      forked: Boolean,
      work: () => Future[A],
      next: Try[A] => Dialogue[Future, Any]
  ): Unit = {
    val id = UUID.randomUUID()
    working.add(id)
    val self = actor.self
    Future
      .delegate(work())(using ExecutionContext.parasitic)
      .onComplete(result => {
        self ! Conversing.Wake(() => {
          working.remove(id)
          advance(forked, next(result))
        })
      })(using ExecutionContext.parasitic)
  }
}

private[pekko] object Conversing {

  /** 処理が終わったか、期限になったので、対話の続きを動かします。 */
  final case class Wake(resume: () => Unit)
}
