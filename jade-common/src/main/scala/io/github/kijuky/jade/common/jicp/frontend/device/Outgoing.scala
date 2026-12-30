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
import java.util.concurrent.atomic.AtomicReference
import scala.annotation.tailrec
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.util.Failure
import scala.util.Success
import scala.util.Try

/** BackEnd へコマンドを送る接続です。1 つずつ順に送り、切れている間のコマンドは、つなぎ直してから送ります。
  *
  * @param incoming BackEnd からのコマンドを受ける接続です
  * @param lost つなぎ直せないまま、待つ時間を過ぎたときに呼びます
  */
private[device] final class Outgoing(
    mediator: Mediator,
    options: FrontEndOptions,
    incoming: Incoming,
    lost: () => Unit
)(using clock: Clock) {
  private val queue = LinkedBlockingDeque[Outgoing.Pending]()
  private val socket = AtomicReference(Option.empty[PacketSocket])
  private val sent = AtomicInteger()
  private val closed = AtomicBoolean()
  private val finished = Promise[Unit]()

  /** @param opened BackEnd を作らせた接続です */
  def start(opened: PacketSocket): Unit = {
    socket.set(Some(opened))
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
      // 送るものが無ければ、接続を確かめます
      val next =
        Option(queue.poll(options.keepAlive.toMillis, TimeUnit.MILLISECONDS))
          .getOrElse(Outgoing.Pending(None, Promise()))
      if (closed.get())
        next.reply.tryFailure(IOException("the front end is closed"))
      else deliver(next)
      run()
    }

  private def finish(): Unit = {
    val ending =
      JicpPacket(
        PacketType.Command,
        JicpPacket.Terminated,
        Array.emptyByteArray
      )
    socket
      .getAndSet(None)
      .foreach(opened => {
        Try(opened.write(ending))
        opened.close()
      })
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
        if ((response.info & JicpPacket.Reconnect) != 0) incoming.refresh()
      case Failure(error) => pending.reply.tryFailure(error)
    }
    ()
  }

  // つなぎ直せる限り、返事が来るまで送り直します
  @tailrec
  private def exchange(packet: JicpPacket, since: Instant): Try[JicpPacket] =
    Try({
      val opened = socket.get().getOrElse(reconnect())
      socket.set(Some(opened))
      opened.write(packet)
      Outgoing.answer(opened, packet)
    }) match {
      case Failure(error: IOException) =>
        socket.getAndSet(None).foreach(_.close())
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

  private def reconnect(): PacketSocket =
    Try(mediator.attach(false)).recover({
      case refused: Mediator.Refused if refused.lost =>
        // BackEnd は、作り直されると、エージェントを通知し直すように頼んできます
        val (opened, _) = mediator.create(incoming.last)
        incoming.refresh()
        opened
    }).fold(
      {
        case refused: Mediator.Refused => throw IOException(refused)
        case error                     => throw error
      },
      identity
    )
}

private object Outgoing {

  /** 送るコマンドです。`command` が無ければ、接続を確かめます。 */
  private final case class Pending(
      command: Option[FrontCommand],
      reply: Promise[FrontCommand]
  )

  @tailrec
  private def answer(opened: PacketSocket, packet: JicpPacket): JicpPacket = {
    val response = opened.read()
    // 前に送って切れたコマンドの返事が、残っていることがあります
    if (packet.session.isEmpty || response.session == packet.session) response
    else answer(opened, packet)
  }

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
