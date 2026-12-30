package io.github.kijuky.jade.common.jicp.frontend.device

import io.github.kijuky.jade.common.FrontEndOptions
import io.github.kijuky.jade.common.jicp.codec.JicpPacket
import io.github.kijuky.jade.common.jicp.codec.PacketType
import io.github.kijuky.jade.common.jicp.frontend.FrontCode
import io.github.kijuky.jade.common.jicp.frontend.FrontCommand
import io.github.kijuky.jade.common.jicp.frontend.FrontValue
import io.github.kijuky.jade.common.model.SessionId

import java.io.IOException
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Instant
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import scala.annotation.tailrec
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.util.Failure
import scala.util.Success
import scala.util.Try

/** BackEnd へコマンドを送る接続です。1 つずつ順に送り、切れている間のコマンドは、つなぎ直してから送ります。
  *
  * @param lost つなぎ直せないまま、待つ時間を過ぎたときに呼びます
  */
private[device] final class Outgoing(
    link: BackEndLink,
    options: FrontEndOptions,
    dormancy: Dormancy,
    lost: () => Unit
)(using clock: Clock) {
  private val queue = LinkedBlockingDeque[Outgoing.Pending]()
  private val sent = AtomicInteger()
  private val closed = AtomicBoolean()
  private val finished = Promise[Unit]()

  def start(): Unit = {
    Thread.ofVirtual().name("jade-front-end-out").start(() => run())
    ()
  }

  /** 送って、返事を待ちます。断られたら、その理由で失敗します。
    *
    * @param urgent 待っているほかのコマンドより先に送るかどうかです
    */
  def call(command: FrontCommand, urgent: Boolean): Future[FrontCommand] = {
    val pending = Outgoing.Pending(Some(command), Promise())
    if (urgent) queue.addFirst(pending) else queue.addLast(pending)
    // 終えた後に入れたものは、誰も送りません
    if (closed.get()) abandon()
    pending.reply.future
  }

  /** 接続が使えるか、すぐに確かめます。使えなければ、つなぎ直すか、BackEnd を作り直します。 */
  def check(): Unit =
    queue.addFirst(Outgoing.Pending(None, Promise()))

  /** 残っているコマンドは送らずに、終えたことを BackEnd に通知して閉じます。 */
  def close(): Future[Unit] = {
    if (closed.compareAndSet(false, true)) check()
    finished.future
  }

  @tailrec
  private def run(): Unit =
    if (closed.get()) finish()
    else {
      val next =
        Option(
          queue.poll(dormancy.patience.toMillis.max(1), TimeUnit.MILLISECONDS)
        )
      if (closed.get())
        next.foreach(
          _.reply.tryFailure(IOException("the front end is closed"))
        )
      else next.fold(idle())(deliver)
      run()
    }

  // 送るものが無ければ、接続を閉じて休むか、使えるか確かめます
  private def idle(): Unit =
    if (dormancy.due) {
      if (!link.rest()) check()
    } else if (!dormancy.resting && dormancy.soon.isEmpty)
      // 時計の刻みの違いで、休む時間の少し前に起きたときは、何もせずに待ち直します
      deliver(Outgoing.Pending(None, Promise()))

  private def finish(): Unit = {
    link.close()
    abandon()
    finished.trySuccess(())
    ()
  }

  private def abandon(): Unit = {
    Iterator
      .continually(Option(queue.poll()))
      .takeWhile(_.isDefined)
      .flatten
      .foreach(_.reply.tryFailure(IOException("the front end is closed")))
  }

  private def deliver(pending: Outgoing.Pending): Unit = {
    if (pending.command.isDefined) dormancy.touch()
    // 切れて送り直すときも同じ番号にして、BackEnd が二重に処理しないようにします
    val number = SessionId(sent.getAndIncrement() % 16)
    val packet =
      pending.command.fold(
        JicpPacket(PacketType.KeepAlive, 0, Array.emptyByteArray)
      )(command => {
        JicpPacket(
          PacketType.Command,
          0,
          FrontCommand.encode(command),
          Some(number),
          None
        )
      })
    exchange(packet, clock.instant) match {
      case Success(response) =>
        pending.reply.tryComplete(Outgoing.read(response, pending))
      case Failure(error) => pending.reply.tryFailure(error)
    }
    ()
  }

  // つなぎ直せる限り、返事が来るまで送り直します
  @tailrec
  private def exchange(packet: JicpPacket, since: Instant): Try[JicpPacket] =
    Try(link.talk(packet)) match {
      case Failure(error: IOException) =>
        if (closed.get()) Failure(error)
        else if (waited(since)) {
          closed.set(true)
          lost()
          Failure(error)
        } else {
          Thread.sleep(options.retry)
          exchange(packet, since)
        }
      case other => other
    }

  private def waited(since: Instant): Boolean =
    clock.instant.isAfter(since.plus(options.maxDisconnection))

}

private object Outgoing {

  /** 送るコマンドです。`command` が無ければ、接続を確かめます。 */
  private final case class Pending(
      command: Option[FrontCommand],
      reply: Promise[FrontCommand]
  )

  private def read(
      response: JicpPacket,
      pending: Pending
  ): Try[FrontCommand] =
    Try({
      if (response.packetType == PacketType.Error)
        throw IOException(String(response.data, StandardCharsets.ISO_8859_1))
      val reply =
        pending.command.fold(FrontCommand.ok(FrontValue.Null))(_ => {
          FrontCommand.decode(response.data)
        })
      if (reply.code == FrontCode.Error)
        throw IllegalStateException(
          reply.params
            .collect({ case FrontValue.Text(text) => text })
            .mkString(": ")
        )
      reply
    })
}
