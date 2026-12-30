package io.github.kijuky.jade.common.jicp.frontend.device

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.FrontEndOptions
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.common.jicp.codec.JicpPacket
import io.github.kijuky.jade.common.jicp.codec.PacketType
import io.github.kijuky.jade.common.jicp.frontend.FrontEndProperties
import io.github.kijuky.jade.common.model.MediatorId

import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicReference
import scala.util.Failure
import scala.util.Success
import scala.util.Try
import scala.util.Using

/** BackEnd の作成と、作った BackEnd への接続です。 */
private[device] final class Mediator(
    leader: Endpoint,
    security: Security,
    options: FrontEndOptions
) {
  private val id = AtomicReference(Option.empty[MediatorId])

  /** BackEnd を作らせて、コマンドを送る接続と、BackEnd の答えた項目を返します。
    *
    * @param last BackEnd から最後に受け取ったコマンドの番号です
    */
  def create(last: Int): (PacketSocket, Map[String, String]) = {
    val again =
      id.get().toSeq.flatMap(known => {
        Seq("mediator-id" -> known.toString, "lastsid" -> last.toString)
      })
    val asked =
      Seq(
        "mediator-class" -> options.mediatorClass.toString,
        "max-disconnection-time" -> options.maxDisconnection.toMillis.toString,
        "keep-alive-time" -> options.keepAlive.toMillis.toString,
        "be-required-services" -> Mediator.Topics
      ) ++ again
    val request =
      JicpPacket(
        PacketType.CreateMediator,
        0,
        FrontEndProperties.write(asked)
      )
    val (socket, answer) = open(request, false)
    val properties = FrontEndProperties.read(answer)
    id.set(properties.get("mediator-id").map(MediatorId.apply))
    (socket, properties)
  }

  /** 作った BackEnd につなぎます。
    *
    * @param incoming BackEnd からのコマンドを受ける接続かどうかです
    */
  def attach(incoming: Boolean): PacketSocket = {
    val request =
      JicpPacket(
        PacketType.ConnectMediator,
        0,
        Array[Byte](if (incoming) 1 else 0),
        None,
        id.get()
      )
    open(request, incoming).head
  }

  /** 接続が無いまま、終えることを通知します。返事はありません。 */
  def leave(): Unit =
    Using.resource(PacketSocket.connect(leader, security, false))(
      _.write(
        JicpPacket(
          PacketType.ConnectMediator,
          JicpPacket.Terminated,
          Array[Byte](0),
          None,
          id.get()
        )
      )
    )

  private def open(
      request: JicpPacket,
      incoming: Boolean
  ): (PacketSocket, Array[Byte]) = {
    val socket = PacketSocket.connect(leader, security, incoming)
    Try({
      socket.write(request)
      val reply = socket.read()
      if (reply.packetType == PacketType.Error)
        throw Mediator.Refused(String(reply.data, StandardCharsets.ISO_8859_1))
      (socket, reply.data)
    }) match {
      case Success(opened) => opened
      case Failure(error)  =>
        socket.close()
        throw error
    }
  }
}

private[device] object Mediator {
  private val Topics = "jade.core.messaging.TopicManagementService"

  /** 相手が断りました。 */
  final class Refused(val reason: String) extends RuntimeException(reason) {

    /** 相手が BackEnd を失いました。作り直せば続けられます。 */
    def lost: Boolean = reason.startsWith("Not-found")
  }
}
