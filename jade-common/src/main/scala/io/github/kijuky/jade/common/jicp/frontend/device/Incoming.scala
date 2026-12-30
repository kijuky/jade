package io.github.kijuky.jade.common.jicp.frontend.device

import io.github.kijuky.jade.common.jicp.codec.JicpPacket
import io.github.kijuky.jade.common.jicp.codec.PacketType
import io.github.kijuky.jade.common.jicp.frontend.FrontCommand

import java.time.Duration
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import scala.annotation.tailrec
import scala.concurrent.Await
import scala.concurrent.Future
import scala.concurrent.duration.*
import scala.util.Failure
import scala.util.Try

/** BackEnd からのコマンドを受ける接続です。切れたら、つなぎ直します。
  *
  * @param refused つなぎ直しを断られたときに呼びます。BackEnd の作り直しは、コマンドを送る接続がします
  */
private[device] final class Incoming(
    mediator: Mediator,
    retry: Duration,
    handle: FrontCommand => Future[FrontCommand],
    refused: () => Unit
) {
  private val socket = AtomicReference(Option.empty[PacketSocket])
  private val closed = AtomicBoolean()
  private val paused = AtomicBoolean()
  private val hurried = Semaphore(0)

  // 返事が届かなければ同じ番号で送り直されるので、つなぎ直しても覚えておきます
  private val answered = AtomicReference(Option.empty[JicpPacket])

  /** 最後に答えたコマンドの番号です。まだ無ければ、最初の番号の 1 つ前です。 */
  def last: Int =
    answered.get().flatMap(_.session).fold(Incoming.NothingYet)(identity)

  def start(): Unit = {
    Thread.ofVirtual().name("jade-front-end-in").start(() => run())
    ()
  }

  /** 今の接続は使えないので、すぐにつなぎ直します。 */
  def refresh(): Unit = {
    hurried.release()
    disconnect()
  }

  def disconnect(): Unit = socket.getAndSet(None).foreach(_.close())

  /** [[resume]] まで、切れてもつなぎ直しません。 */
  def pause(): Unit = paused.set(true)

  def resume(): Unit = {
    paused.set(false)
    hurried.release()
  }

  def close(): Unit = {
    closed.set(true)
    refresh()
  }

  @tailrec
  private def run(): Unit =
    if (!closed.get()) {
      Try({
        val opened = mediator.attach(true)
        socket.set(Some(opened))
        hurried.drainPermits()
        // 閉じるのと入れ違いなら、残しません
        if (closed.get()) opened.close()
        serveAll(opened)
      }) match {
        case Failure(_: Mediator.Refused) => refused()
        case _                            => ()
      }
      waitTurn()
      run()
    }

  @tailrec
  private def waitTurn(): Unit =
    if (!closed.get()) {
      if (paused.get()) {
        hurried.acquire()
        waitTurn()
      } else {
        hurried.tryAcquire(retry.toMillis, TimeUnit.MILLISECONDS)
        ()
      }
    }

  // 接続が切れると、例外で終わります
  @tailrec
  private def serveAll(opened: PacketSocket): Unit = {
    serve(opened)
    serveAll(opened)
  }

  private def serve(opened: PacketSocket): Unit = {
    val packet = opened.read()
    if (packet.packetType != PacketType.Response) {
      val again =
        answered
          .get()
          .filter(_ => packet.session.isDefined)
          .filter(_.session == packet.session)
      opened.write(again.getOrElse(answer(packet)))
    }
  }

  private def answer(packet: JicpPacket): JicpPacket = {
    val data =
      if (packet.packetType == PacketType.KeepAlive) Array.emptyByteArray
      else {
        val answer =
          Try(Await.result(handle(FrontCommand.decode(packet.data)), 1.minute))
            .fold(
              error => FrontCommand.failed(error.toString),
              identity
            )
        FrontCommand.encode(answer)
      }
    val response =
      JicpPacket(PacketType.Response, 0, data, packet.session, None)
    if (packet.session.isDefined) answered.set(Some(response))
    response
  }
}

private[device] object Incoming {

  /** まだコマンドを受け取っていないときの、[[Incoming.last]] です。 */
  val NothingYet = 15
}
