// Written with reference to JADE 4.6.0. Notice added on 2026-12-30.
// Copyright (C) 2000 CSELT S.p.A. and Telecom Italia S.p.A. (JADE), 2026 kijuky. LGPL 2.1.

package io.github.kijuky.jade.common.jicp.frontend.http

import io.github.kijuky.jade.common.jicp.codec.JicpPacket
import io.github.kijuky.jade.common.jicp.frontend.Downstream
import io.github.kijuky.jade.common.model.SessionId
import scodec.bits.BitVector
import scodec.bits.ByteVector

import java.util.concurrent.atomic.AtomicReference
import scala.concurrent.Promise

/** FrontEnd へのコマンドを、HTTP の応答で渡します。
  *
  * FrontEnd は、前のコマンドの返事をリクエストで送り、応答で次のコマンドを受け取ります。次のコマンドが無ければ、できるまで応答を待たせます。
  */
private[http] final class HttpPoll extends Downstream.Pipe {
  private val state =
    AtomicReference(HttpPoll.State(Vector.empty, None, None, false))

  /** 応答を待たせているリクエストがあるかどうかです。 */
  def waiting: Boolean =
    state.get().waiter.exists(!_.isCompleted)

  // つながっていない間も溜めるので、入らないことはありません
  override def offer(frame: ByteVector): Boolean = {
    synchronized {
      val (_, packets) = JicpPacket.feed(BitVector.empty, frame)
      packets.foreach(packet => {
        val current = state.get()
        val passed = current.waiter.exists(_.trySuccess(Some(packet)))
        state.set(
          if (passed) current.copy(unanswered = Some(packet), waiter = None)
          else current.copy(queue = current.queue :+ packet)
        )
      })
    }
    true
  }

  override def complete(): Unit =
    synchronized {
      reset()
      state.set(state.get().copy(ended = true))
    }

  /** 待たせている応答を、コマンドを渡さずに返します。 */
  def reset(): Unit =
    synchronized {
      val current = state.get()
      current.waiter.foreach(_.trySuccess(None))
      state.set(current.copy(waiter = None))
    }

  /** 渡したコマンドの返事を受けて、次のコマンドを返します。返事の来ていないコマンドは、もう一度渡します。
    *
    * @param answered 返事の番号です。つないで最初のリクエストには、ありません
    * @return 閉じたか、別のリクエストが来たら、`None` になります
    */
  def next(answered: Option[SessionId]): Promise[Option[JicpPacket]] =
    synchronized {
      reset()
      val current = state.get()
      val lost = current.unanswered.filter(_.session != answered)
      val queue = lost.toVector ++ current.queue
      val waiter = Promise[Option[JicpPacket]]()
      if (current.ended) waiter.success(None)
      else if (queue.nonEmpty) waiter.success(queue.headOption)
      state.set(
        current.copy(queue.drop(1), queue.headOption, Some(waiter))
      )
      waiter
    }
}

private object HttpPoll {

  /** @param queue まだ渡していないコマンドです
    * @param unanswered 渡して、返事を待っているコマンドです
    * @param waiter 待たせている応答です
    */
  private final case class State(
      queue: Vector[JicpPacket],
      unanswered: Option[JicpPacket],
      waiter: Option[Promise[Option[JicpPacket]]],
      ended: Boolean
  )
}
