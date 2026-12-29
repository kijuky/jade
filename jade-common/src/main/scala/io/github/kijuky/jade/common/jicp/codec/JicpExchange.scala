// Written with reference to JADE 4.6.0. Notice added on 2026-12-29.
// Copyright (C) 2000 CSELT S.p.A. and Telecom Italia S.p.A. (JADE), 2026 kijuky. LGPL 2.1.

package io.github.kijuky.jade.common.jicp.codec

import io.github.kijuky.jade.common.jicp.protocol.Command
import scodec.bits.BitVector

import java.nio.charset.StandardCharsets

/** JICP の命令と応答の枠です。1 つの接続で、命令を送って応答を受け取ります。 */
private[jade] object JicpExchange {

  /** 命令を送る枠です。送ったら接続を終える印を付けます。 */
  def request(command: Command): JicpPacket =
    JicpPacket(PacketType.Command, JicpPacket.Terminated, encode(command))

  /** `request` への応答の枠です。接続を終える印は、命令のものを返します。 */
  def response(request: JicpPacket, command: Command): JicpPacket =
    JicpPacket(
      PacketType.Response,
      request.info & JicpPacket.Terminated,
      encode(command)
    )

  /** 命令を処理できなかったことを知らせる枠です。 */
  def error(problem: Throwable): JicpPacket =
    JicpPacket(
      PacketType.Error,
      0,
      problem.toString.getBytes(StandardCharsets.ISO_8859_1)
    )

  /** 届いた命令の枠から、命令を読みます。 */
  def command(packet: JicpPacket): Command =
    decode(packet.data)

  /** 応答の枠から、応答を読みます。応答でなければ、届いた理由で失敗します。 */
  def reply(packet: JicpPacket): Command = {
    require(
      packet.packetType == PacketType.Response,
      String(packet.data, StandardCharsets.ISO_8859_1)
    )
    decode(packet.data)
  }

  private def encode(command: Command): Array[Byte] =
    ValueCodecs.command.encode(command).require.toByteArray

  private def decode(data: Array[Byte]): Command =
    ValueCodecs.command.decodeValue(BitVector.view(data)).require
}
