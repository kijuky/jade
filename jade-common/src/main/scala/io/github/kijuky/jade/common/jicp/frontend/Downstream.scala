// Written with reference to JADE 4.6.0. Notice added on 2026-12-29.
// Copyright (C) 2000 CSELT S.p.A. and Telecom Italia S.p.A. (JADE), 2026 kijuky. LGPL 2.1.

package io.github.kijuky.jade.common.jicp.frontend

import io.github.kijuky.jade.common.jicp.codec.JicpPacket
import io.github.kijuky.jade.common.jicp.codec.PacketType
import io.github.kijuky.jade.common.model.SessionId
import scodec.bits.ByteVector

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** FrontEnd にコマンドを送るインターフェースです。接続が切れている間のコマンドは取っておき、再接続されたら送ります。 */
private[jade] final class Downstream(first: Int) {

  /** @param awaited まだ返事の無い、最後に送ったコマンドの番号です */
  private final case class State(
      queue: Option[Downstream.Pipe],
      pending: Vector[ByteVector],
      awaited: Option[SessionId]
  )

  private val state = AtomicReference(State(None, Vector.empty, None))
  private val asleep = AtomicBoolean()
  private val sent = AtomicInteger(first)

  /** @return
    *   送ったコマンドの番号。FrontEnd の返事にも同じ番号が付きます
    */
  def send(command: FrontCommand): SessionId = {
    synchronized {
      val number = SessionId(sent.getAndIncrement() % 16)
      // セッションの番号は、FrontEnd が同じコマンドの再送を見分けるのに使います
      val packet =
        JicpPacket(
          PacketType.Command,
          0,
          FrontCommand.encode(command),
          Some(number),
          None
        ).encode
      val current = state.get()
      current.queue.fold(
        state.set(current.copy(pending = current.pending :+ packet))
      )(queue => {
        // 入らなければ順番の番号が飛ぶので、接続を切って、FrontEnd に状態を通知し直させます
        if (!queue.offer(packet)) queue.complete()
        state.set(current.copy(awaited = Some(number)))
      })
      number
    }
  }

  def attach(queue: Downstream.Pipe): Unit = {
    synchronized {
      val queued = state.get().pending.forall(queue.offer)
      // send と同じく、番号が飛ぶときは接続を切ります
      if (!queued) queue.complete()
      state.set(State(Some(queue), Vector.empty, None))
    }
  }

  /** `queue` の接続が切れました。 */
  def detach(queue: Downstream.Pipe): Unit = {
    synchronized {
      if (state.get().queue.contains(queue))
        state.set(State(None, state.get().pending, None))
    }
  }

  /** `number` のコマンドに、返事がありました。 */
  def answered(number: Option[SessionId]): Unit = {
    synchronized {
      val current = state.get()
      if (current.awaited == number) state.set(current.copy(awaited = None))
    }
  }

  /** FrontEnd が休むので、接続を閉じます。返事を待っているコマンドがあれば、閉じずに `false` を返します。 */
  def rest(): Boolean =
    synchronized {
      val current = state.get()
      val idle = current.queue.isDefined && current.awaited.isEmpty
      if (idle) {
        asleep.set(true)
        state.set(State(None, Vector.empty, None))
        current.queue.foreach(_.complete())
      }
      idle
    }

  def resting: Boolean = asleep.get()

  /** 休むのをやめます。休んでいなければ `false` です。 */
  def wake(): Boolean = asleep.getAndSet(false)

  def attached: Boolean =
    state.get().queue.isDefined

  def close(): Unit = {
    synchronized {
      state.get().queue.foreach(_.complete())
    }
  }
}

private[jade] object Downstream {

  /** FrontEnd への 1 本の接続の、送る側です。 */
  trait Pipe {

    /** 送る枠を入れます。入らなければ `false` です。 */
    def offer(frame: ByteVector): Boolean

    /** 送り終えたら、接続を閉じます。 */
    def complete(): Unit
  }
}
