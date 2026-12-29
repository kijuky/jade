// Written with reference to JADE 4.6.0. Notice added on 2026-12-29.
// Copyright (C) 2000 CSELT S.p.A. and Telecom Italia S.p.A. (JADE), 2026 kijuky. LGPL 2.1.

package io.github.kijuky.jade.pekko.jicp.frontend

import io.github.kijuky.jade.common.jicp.codec.JicpPacket
import io.github.kijuky.jade.common.jicp.codec.PacketType
import io.github.kijuky.jade.common.model.SessionId
import io.github.kijuky.jade.pekko.jicp.codec.frame
import org.apache.pekko.stream.BoundedSourceQueue
import org.apache.pekko.stream.QueueOfferResult
import org.apache.pekko.util.ByteString

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** FrontEnd に命令を送る口です。接続が切れている間の命令は取っておき、つなぎ直されたら送ります。 */
private[jicp] final class Downstream(first: Int) {

  private final case class State(
      queue: Option[BoundedSourceQueue[ByteString]],
      pending: Vector[ByteString]
  )

  private val state = AtomicReference(State(None, Vector.empty))
  private val sent = AtomicInteger(first)

  /** @return
    *   送った命令の番号。FrontEnd の返事にも同じ番号が付きます
    */
  def send(command: FrontCommand): SessionId = {
    synchronized {
      val number = SessionId(sent.getAndIncrement() % 16)
      // セッションの番号は、FrontEnd が同じ命令の再送を見分けるのに使います
      val packet =
        JicpPacket(
          PacketType.Command,
          0,
          FrontCommand.encode(command),
          Some(number),
          None
        ).frame
      val current = state.get()
      current.queue.fold(
        state.set(current.copy(pending = current.pending :+ packet))
      )(queue => {
        queue.offer(packet) match {
          case QueueOfferResult.Enqueued => ()
          // 順番の番号が飛ぶので、接続を切って、FrontEnd に状態を知らせ直させます
          case _ => queue.complete()
        }
      })
      number
    }
  }

  def attach(queue: BoundedSourceQueue[ByteString]): Unit = {
    synchronized {
      val queued =
        state.get().pending.forall(queue.offer(_) == QueueOfferResult.Enqueued)
      // send と同じく、番号が飛ぶときは接続を切ります
      if (!queued) queue.complete()
      state.set(State(Some(queue), Vector.empty))
    }
  }

  /** `queue` の接続が切れました。 */
  def detach(queue: BoundedSourceQueue[ByteString]): Unit = {
    synchronized {
      if (state.get().queue.contains(queue))
        state.set(State(None, state.get().pending))
    }
  }

  def attached: Boolean =
    state.get().queue.isDefined

  def close(): Unit = {
    synchronized {
      state.get().queue.foreach(_.complete())
    }
  }
}
