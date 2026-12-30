package io.github.kijuky.jade.common.delivery

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.AgentName
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.common.runtime.Engine
import io.github.kijuky.jade.common.storage.ChangeLog

import java.nio.file.Path
import java.time.Clock
import java.time.Duration as JavaDuration
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.duration.*
import scala.util.Try

/** 届かなかったメッセージをファイルに残し、送り直します。JADE の PersistentDeliveryService にあたります。
  *
  * [[start]] までは、何も残しません。
  */
private[jade] final class KeptMessages(engine: Engine)(using clock: Clock) {
  private val active = AtomicReference(Option.empty[KeptMessages.Active])
  private val closed = AtomicBoolean()

  /** 前に `file` に残したものを戻し、`every` ごとに送り直します。
    *
    * @param decide 届かなかったメッセージを、どれだけ残すかです
    * @param send 送り直します。また届かなければ、[[keep]] を呼びます
    */
  def start(
      file: Path,
      every: JavaDuration,
      decide: AclMessage => Retention,
      send: (AclMessage, AgentId) => Unit
  ): Unit =
    synchronized({
      require(active.get().isEmpty, "already keeping messages")
      val log = ChangeLog(file, "jade-messages-1")
      val restored = KeptLog.replay(log.read())
      log.rewrite(restored.map(KeptLog.kept))
      active.set(
        Some(KeptMessages.Active(log, decide, send, restored.toVector))
      )
      repeat(every.toMillis.millis)
    })

  /** 残せば `true` です。残さないものは、呼び出し元が、届かなかったことを送信者に通知します。 */
  def keep(message: AclMessage, receiver: AgentId): Boolean =
    synchronized({
      active
        .get()
        .filter(_ => DeliveryFailure.notifies(message))
        .exists(found => {
          due(found, message).exists(until => {
            val marked =
              message.copy(userParameters =
                message.userParameters
                  .updated(KeptMessages.DueDate, until.toString)
              )
            val id = UUID.randomUUID().toString
            save(found, KeptLog.Entry(id, receiver, marked))
          })
        })
    })

  /** `localName` 宛てに残したものを送り直します。エージェントが起動したときに呼びます。 */
  def flush(localName: LocalName): Unit =
    resend(entry => {
      AgentName.key(entry.receiver.localName) == AgentName.key(localName)
    })

  /** 送り直すのをやめます。残したものは、ファイルに残ります。 */
  def close(): Unit = closed.set(true)

  private def save(found: KeptMessages.Active, entry: KeptLog.Entry): Boolean =
    if (found.entries.size >= KeptMessages.Capacity) {
      engine.warn("too many undelivered messages are kept")
      false
    } else {
      val entries = found.entries :+ entry
      val saved = record(found, KeptLog.kept(entry), entries)
      if (saved) active.set(Some(found.copy(entries = entries)))
      saved
    }

  // 残す期限です。残さないか、期限を過ぎていれば None です。
  // 送り直して届かなかったものは、最初に残したときの期限のままです
  private def due(
      found: KeptMessages.Active,
      message: AclMessage
  ): Option[Long] = {
    val now = clock.millis()
    val marked =
      message.userParameters
        .get(KeptMessages.DueDate)
        .flatMap(_.toLongOption)
        .filter(_ != KeptMessages.Never)
    val until =
      found.decide(message) match {
        case Retention.Discard      => Some(now)
        case Retention.Within(time) => Some(now + time.toMillis)
        case Retention.Forever      => None
      }
    (marked ++ until).minOption.fold(Option(KeptMessages.Never))(
      Option(_).filter(_ > now)
    )
  }

  private def resend(wanted: KeptLog.Entry => Boolean): Unit = {
    val sending =
      synchronized({
        active.get().filterNot(_ => closed.get()).fold(Nil)(found => {
          val (taken, left) = found.entries.partition(wanted)
          // ファイルから消せなくても、送ります
          if (taken.nonEmpty) {
            active.set(Some(found.copy(entries = left)))
            record(found, KeptLog.sent(taken), left)
          }
          taken.map(entry => () => found.send(entry.message, entry.receiver))
        })
      })
    sending.foreach(_.apply())
  }

  private def record(
      found: KeptMessages.Active,
      change: Seq[String],
      left: Vector[KeptLog.Entry]
  ): Boolean =
    Try(found.log.append(Seq(change), left.size)(left.map(KeptLog.kept)))
      .fold(
        error => {
          engine.warn(s"cannot save undelivered messages: $error")
          false
        },
        _ => true
      )

  private def repeat(every: FiniteDuration): Unit = {
    given ExecutionContext = engine.executionContext
    engine
      .after(every)(Future(resend(_ => true)))
      .foreach(_ => if (!closed.get()) repeat(every))
  }
}

private[jade] object KeptMessages {

  /** 残す期限の、ユーザー定義の項目です。JADE と同じ名前で、1970 年からのミリ秒です。 */
  val DueDate = "JADE-persistentdelivery-duedate"

  private val Never = -1L

  // 宛先の無いメッセージを送り続けられても、メモリーを使い切らないようにします
  private val Capacity = 10000

  private final case class Active(
      log: ChangeLog,
      decide: AclMessage => Retention,
      send: (AclMessage, AgentId) => Unit,
      entries: Vector[KeptLog.Entry]
  )
}
