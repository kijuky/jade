// Written with reference to JADE 4.6.0. Notice added on 2026-12-29.
// Copyright (C) 2000 CSELT S.p.A. and Telecom Italia S.p.A. (JADE), 2026 kijuky. LGPL 2.1.

package io.github.kijuky.jade.pekko.jicp.codec

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.common.jicp.codec.JicpPacket
import io.github.kijuky.jade.common.jicp.codec.PacketType
import io.github.kijuky.jade.common.jicp.codec.ValueCodecs
import io.github.kijuky.jade.common.jicp.protocol.Command
import io.github.kijuky.jade.common.jicp.protocol.NodeRef
import io.github.kijuky.jade.pekko.Listening
import io.github.kijuky.jade.pekko.assembly.Scope
import org.apache.pekko.stream.IgnoreComplete
import org.apache.pekko.stream.KillSwitches
import org.apache.pekko.stream.Materializer
import org.apache.pekko.stream.SharedKillSwitch
import org.apache.pekko.stream.scaladsl.Flow
import org.apache.pekko.stream.scaladsl.Keep
import org.apache.pekko.stream.scaladsl.Sink
import org.apache.pekko.stream.scaladsl.Source
import org.apache.pekko.stream.scaladsl.Tcp
import org.apache.pekko.util.ByteString
import scodec.bits.BitVector

import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.duration.*
import scala.util.Success

/** JICP で命令を送受信します。送るときは、命令ごとに接続します。 */
private[pekko] final class JicpTransport private (
    val address: Endpoint,
    binding: Tcp.ServerBinding,
    connections: SharedKillSwitch,
    security: Security
)(using scope: Scope) {
  private val system = scope.system
  private given ExecutionContext = system.executionContext
  private given Materializer = scope.materializer

  /** ノードのすべての宛先に命令を送ります。 */
  def callAll(node: NodeRef, command: Command): Future[Seq[Command]] =
    Future.traverse(node.addresses)(call(_, command))

  /** 命令を送ります。応答が届くと完了します。 */
  def call(to: Endpoint, command: Command): Future[Command] = {
    val request =
      JicpPacket(
        PacketType.Command,
        JicpPacket.Terminated,
        JicpTransport.encode(command)
      )
    val remote = InetSocketAddress(to.host.value, to.port.number)
    val connection =
      security.containers.fold(
        Tcp(system).outgoingConnection(remote, connectTimeout = 10.seconds)
      )(context => {
        Tcp(system).outgoingConnectionWithTls(
          remote,
          () => security.engine(context, true),
          localAddress = None,
          options = Nil,
          connectTimeout = 10.seconds,
          idleTimeout = 1.minute,
          verifySession = _ => Success(()),
          closing = IgnoreComplete
        )
      })
    // 送る側を閉じると相手が接続を切るので、応答を受け取るまで開けておきます
    Source
      .single(request.frame)
      .concat(Source.never[ByteString])
      .via(connection)
      .via(framing)
      .completionTimeout(30.seconds)
      .runWith(Sink.head)
      .map(reply => {
        require(
          reply.packetType == PacketType.Response,
          String(reply.data, StandardCharsets.ISO_8859_1)
        )
        JicpTransport.decode(reply.data)
      })
  }

  def close(): Future[Unit] = {
    connections.shutdown()
    binding.unbind().map(_ => ())
  }
}

private[pekko] object JicpTransport {

  /** 命令の受け付けを始めます。
    *
    * @param handle 受け取った命令の応答を返します。時間がかかってもかまいません
    */
  def bind(
      at: Endpoint,
      security: Security,
      onError: String => Unit
  )(
      handle: Command => Future[Command]
  )(using scope: Scope): Future[JicpTransport] = {
    val system = scope.system
    given ExecutionContext = system.executionContext
    given Materializer = scope.materializer
    // 閉じるときに、開いたままの接続を切ります
    val connections = KillSwitches.shared("jicp")
    Listening
      .on(security, at)(using system)
      .to(Sink.foreach(connection => {
        connection.handleWith(serve(connections, handle, onError))
        ()
      }))
      .run()
      .map(binding => {
        val address = Endpoint(at.host, Port(binding.localAddress.getPort))
        JicpTransport(address, binding, connections, security)
      })
  }

  // 1 つの接続で命令が続けて来ることがあるので、届いた順に 1 つずつ答えます。
  // 接続を終える印の付いた命令でも、こちらからは切りません。返事を書く前に切れてしまうので、相手が切るのを待ちます
  private def serve(
      connections: SharedKillSwitch,
      handle: Command => Future[Command],
      onError: String => Unit
  )(using ExecutionContext): Flow[ByteString, ByteString, ?] =
    framing
      .mapAsync(1)(reply(_, handle, onError))
      .viaMat(connections.flow)(Keep.right)
      .recover(error => {
        onError(s"connection failed: $error")
        ByteString.empty
      })

  private def reply(
      request: JicpPacket,
      handle: Command => Future[Command],
      onError: String => Unit
  )(using ExecutionContext): Future[ByteString] =
    Future
      .delegate(handle(decode(request.data)))
      .map(response => {
        JicpPacket(
          PacketType.Response,
          request.info & JicpPacket.Terminated,
          encode(response)
        )
      })
      .recover(error => {
        onError(s"cannot handle a command: $error")
        val reason = error.toString.getBytes(StandardCharsets.ISO_8859_1)
        JicpPacket(PacketType.Error, 0, reason)
      })
      .map(_.frame)

  private def encode(command: Command): Array[Byte] =
    ValueCodecs.command.encode(command).require.toByteArray

  private def decode(data: Array[Byte]): Command =
    ValueCodecs.command.decodeValue(BitVector.view(data)).require
}
