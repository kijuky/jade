package io.github.kijuky.jade.zio

import io.github.kijuky.jade.common.dialogue.Dialogue
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.MessageTemplate
import zio.Clock
import zio.Duration
import zio.Random
import zio.UIO
import zio.ZIO

import java.time.Instant

/** [[Dialogue]] を ZIO にします。 */
private[zio] final class Conversing(agent: AgentContext) {

  def run[R, E <: Throwable, A](
      dialogue: Dialogue[[B] =>> ZIO[R, E, B], A]
  ): ZIO[R, Throwable, A] =
    dialogue match {
      case Dialogue.Done(value)         => ZIO.succeed(value)
      case Dialogue.Failed(reason)      => ZIO.fail(reason)
      case Dialogue.Send(message, next) =>
        agent.send(message) *> go(next())
      case Dialogue.Stamp(next) =>
        Random.nextUUID
          .zip(Clock.instant)
          .flatMap((id, now) => go(next(id.toString, now)))
      case Dialogue.Fork(child, next) =>
        go(child())
          .tapErrorCause(
            ZIO.logWarningCause(s"a dialogue of ${agent.id.name} failed", _)
          )
          .fork *> go(next())
      case Dialogue.Receive(template, until, next) =>
        receive(template, until).flatMap(message => go(next(message)))
      case Dialogue.Perform(work, next) =>
        ZIO.suspend(work()).absorb.either.flatMap(got => go(next(got.toTry)))
    }

  // 利用する側の関数が例外を投げても、対話の失敗にします
  private def go[R, E <: Throwable, A](
      dialogue: => Dialogue[[B] =>> ZIO[R, E, B], A]
  ): ZIO[R, Throwable, A] =
    ZIO.suspend(run(dialogue))

  private def receive(
      template: MessageTemplate,
      until: Option[Instant]
  ): UIO[Option[AclMessage]] =
    until.fold(agent.receive(template).asSome)(limit => {
      Clock.instant.flatMap(now => {
        val left = Duration.fromInterval(now, limit)
        if (left.isNegative) agent.poll(template)
        else agent.receive(template, left)
      })
    })
}
