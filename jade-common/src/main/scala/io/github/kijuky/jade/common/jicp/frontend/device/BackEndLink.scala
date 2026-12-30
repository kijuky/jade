package io.github.kijuky.jade.common.jicp.frontend.device

import io.github.kijuky.jade.common.jicp.codec.JicpPacket
import io.github.kijuky.jade.common.jicp.codec.PacketType

import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import scala.annotation.tailrec
import scala.util.Failure
import scala.util.Success
import scala.util.Try

/** BackEnd へ枠を送り、返事を待つ接続です。無ければ、つなぐか、BackEnd を作り直させます。
  *
  * @param opened BackEnd を作らせた接続です
  * @param incoming BackEnd からのコマンドを受ける接続です
  */
private[device] final class BackEndLink(
    mediator: Mediator,
    opened: PacketSocket,
    incoming: Incoming,
    dormancy: Dormancy
) {
  private val socket = AtomicReference(Option(opened))

  /** 送って、返事を返します。切れたら、閉じて `IOException` で失敗します。 */
  def talk(packet: JicpPacket): JicpPacket =
    Try({
      val current = socket.get().getOrElse(reconnect())
      socket.set(Some(current))
      current.write(packet)
      BackEndLink.answer(current, packet)
    }) match {
      case Success(response) =>
        // 受ける接続が切れていることは、BackEnd のほうが先に気づくことがあります
        if ((response.info & JicpPacket.Reconnect) != 0) incoming.refresh()
        response
      case Failure(error) =>
        disconnect()
        throw error
    }

  /** 使っていない接続を閉じて、休みます。BackEnd が、送るものを残していれば、断られて休みません。
    *
    * @return 接続が切れていて、頼めなかったら `false` です
    */
  def rest(): Boolean = {
    // 先に止めないと、受ける接続が、閉じられたときにつなぎ直します
    incoming.pause()
    dormancy.touch()
    val reply =
      Try(talk(JicpPacket(PacketType.DropDown, 0, Array.emptyByteArray)))
    if (reply.toOption.exists(_.packetType == PacketType.Response)) {
      dormancy.rest()
      incoming.disconnect()
      disconnect()
    } else incoming.resume()
    reply.isSuccess
  }

  /** 終えたことを通知して、閉じます。 */
  def close(): Unit = {
    val ending =
      JicpPacket(
        PacketType.Command,
        JicpPacket.Terminated,
        Array.emptyByteArray
      )
    if (dormancy.resting) Try(mediator.leave())
    socket.get().foreach(current => Try(current.write(ending)))
    disconnect()
  }

  private def disconnect(): Unit = socket.getAndSet(None).foreach(_.close())

  private def reconnect(): PacketSocket = {
    val made = attached()
    if (dormancy.wake()) incoming.resume()
    made
  }

  private def attached(): PacketSocket =
    Try(mediator.attach(false)) match {
      case Success(made)                                  => made
      case Failure(error: Mediator.Refused) if error.lost =>
        // BackEnd は、作り直されると、エージェントを通知し直すように頼んできます
        val (made, _) = mediator.create(incoming.last)
        incoming.refresh()
        made
      case Failure(error: Mediator.Refused) => throw IOException(error)
      case Failure(error)                   => throw error
    }
}

private object BackEndLink {

  @tailrec
  private def answer(opened: PacketSocket, packet: JicpPacket): JicpPacket = {
    val response = opened.read()
    // 前に送って切れたコマンドの返事が、残っていることがあります
    if (packet.session.isEmpty || response.session == packet.session) response
    else answer(opened, packet)
  }
}
