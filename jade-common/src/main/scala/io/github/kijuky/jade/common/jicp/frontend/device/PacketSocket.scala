package io.github.kijuky.jade.common.jicp.frontend.device

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.common.jicp.codec.JicpPacket
import scodec.bits.BitVector
import scodec.bits.ByteVector

import java.io.EOFException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicReference
import scala.annotation.tailrec

/** BackEnd との 1 本の接続です。読み書きは、終わるまで呼び出し元のスレッドを止めます。 */
private[device] final class PacketSocket(socket: Socket) extends AutoCloseable {
  private val received =
    AtomicReference((BitVector.empty, Vector.empty[JicpPacket]))

  def write(packet: JicpPacket): Unit = {
    val output = socket.getOutputStream
    output.write(packet.encode.toArray)
    output.flush()
  }

  /** 枠が 1 つそろうまで待ちます。 */
  @tailrec
  def read(): JicpPacket =
    received.get() match {
      case (rest, next +: others) =>
        received.set((rest, others))
        next
      case (rest, _) =>
        val buffer = Array.ofDim[Byte](PacketSocket.ChunkBytes)
        val count = socket.getInputStream.read(buffer)
        if (count < 0) throw EOFException("the back end closed the connection")
        received.set(JicpPacket.feed(rest, ByteVector(buffer, 0, count)))
        read()
    }

  override def close(): Unit = socket.close()
}

private[device] object PacketSocket {
  private val ChunkBytes = 64 * 1024
  private val TimeoutMillis = 30_000

  /** @param patient 相手からのコマンドを、いつまでも待つ接続かどうかです */
  def connect(
      to: Endpoint,
      security: Security,
      patient: Boolean
  ): PacketSocket = {
    val socket =
      security.containers.fold(Socket())(_.getSocketFactory.createSocket())
    socket.connect(
      InetSocketAddress(to.host.value, to.port.number),
      TimeoutMillis
    )
    socket.setSoTimeout(if (patient) 0 else TimeoutMillis)
    socket.setKeepAlive(true)
    PacketSocket(socket)
  }
}
