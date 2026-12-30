package io.github.kijuky.jade.common.dialogue

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.MessageTemplate

import java.time.Instant
import scala.util.Failure
import scala.util.Success
import scala.util.Try

/** 対話の手順です。送る、待つ、処理する、を並べたもので、どのランタイムでも動かせます。JADE の `jade.proto` の Behaviour にあたります。
  *
  * FIPA のプロトコルは [[AchieveRE]]、[[ContractNet]]、[[Propose]]、[[Subscription]]、[[TwoPhaseCommit]] にあります。
  * jade-on-pekko では `Dialogues.run` に、jade-on-zio では `AgentContext.run` に渡します。
  *
  * @tparam F 処理の型です。jade-on-pekko では `Future`、jade-on-zio では `ZIO` です
  */
enum Dialogue[F[_], +A] {

  /** 終わりです。 */
  case Done[F1[_], A1](value: A1) extends Dialogue[F1, A1]

  /** 続けられなくなりました。 */
  case Failed[F1[_], A1](reason: Throwable) extends Dialogue[F1, A1]

  /** 自分を送信者にして送ります。 */
  case Send[F1[_], A1](message: AclMessage, next: () => Dialogue[F1, A1])
      extends Dialogue[F1, A1]

  /** 条件に合うメッセージを待ちます。`until` を過ぎると `None` です。 */
  case Receive[F1[_], A1](
      template: MessageTemplate,
      until: Option[Instant],
      next: Option[AclMessage] => Dialogue[F1, A1]
  ) extends Dialogue[F1, A1]

  /** 処理を動かして、終わるのを待ちます。 */
  case Perform[F1[_], B, A1](
      work: () => F1[B],
      next: Try[B] => Dialogue[F1, A1]
  ) extends Dialogue[F1, A1]

  /** 新しい ID と、今の時刻を使います。 */
  case Stamp[F1[_], A1](next: (String, Instant) => Dialogue[F1, A1])
      extends Dialogue[F1, A1]

  /** `child` を、同じエージェントで並行に始めます。失敗しても、ほかの対話は続けます。 */
  case Fork[F1[_], A1](
      child: () => Dialogue[F1, Any],
      next: () => Dialogue[F1, A1]
  ) extends Dialogue[F1, A1]

  def flatMap[B](f: A => Dialogue[F, B]): Dialogue[F, B] =
    this match {
      case Done(value)         => f(value)
      case Failed(reason)      => Failed(reason)
      case Send(message, next) => Send(message, () => next().flatMap(f))
      case Receive(template, until, next) =>
        Receive(template, until, message => next(message).flatMap(f))
      case Perform(work, next) => Perform(work, next(_).flatMap(f))
      case Stamp(next)         => Stamp((id, now) => next(id, now).flatMap(f))
      case Fork(child, next)   => Fork(child, () => next().flatMap(f))
    }

  def map[B](f: A => B): Dialogue[F, B] =
    flatMap(value => Done(f(value)))

  /** 結果を捨てて、`next` に続けます。 */
  def andThen[B](next: => Dialogue[F, B]): Dialogue[F, B] =
    flatMap(_ => next)
}

object Dialogue {

  def done[F[_], A](value: A): Dialogue[F, A] =
    Done(value)

  def unit[F[_]]: Dialogue[F, Unit] =
    Done(())

  def failed[F[_], A](reason: Throwable): Dialogue[F, A] =
    Failed(reason)

  def send[F[_]](message: AclMessage): Dialogue[F, Unit] =
    Send(message, () => Done(()))

  /** 条件に合うメッセージが届くまで待ちます。 */
  def receive[F[_]](template: MessageTemplate): Dialogue[F, AclMessage] =
    // 期限が無いので、None にはなりません
    Receive(template, None, _.fold(receive(template))(Done.apply))

  /** `until` を過ぎると `None` です。 */
  def receive[F[_]](
      template: MessageTemplate,
      until: Option[Instant]
  ): Dialogue[F, Option[AclMessage]] =
    Receive(template, until, Done(_))

  /** 処理が失敗すると、対話も失敗します。 */
  def perform[F[_], A](work: => F[A]): Dialogue[F, A] =
    Perform(
      () => work,
      {
        case Success(value)  => Done(value)
        case Failure(reason) => Failed(reason)
      }
    )

  /** 処理の失敗を、結果として受け取ります。 */
  def attempt[F[_], A](work: => F[A]): Dialogue[F, Try[A]] =
    Perform(() => work, Done(_))

  def stamp[F[_]]: Dialogue[F, (String, Instant)] =
    Stamp((id, now) => Done((id, now)))

  def fork[F[_], A](child: => Dialogue[F, A]): Dialogue[F, Unit] =
    Fork(() => child, () => Done(()))

  /** `messages` を順に送ります。 */
  def sendAll[F[_]](messages: Seq[AclMessage]): Dialogue[F, Unit] =
    messages match {
      case message +: rest => Send(message, () => sendAll(rest))
      case _               => unit
    }

  /** `step` を繰り返します。 */
  def forever[F[_], A](step: => Dialogue[F, Any]): Dialogue[F, A] =
    step.flatMap(_ => forever(step))
}
