package io.github.kijuky.jade.common.delivery

import io.github.kijuky.jade.common.jicp.codec.LeapAgent
import io.github.kijuky.jade.common.jicp.codec.MessageCodecs
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import scodec.Codec
import scodec.bits.BitVector

/** 残したメッセージを、変化の並びにします。メッセージは、保護されたものもバイト列もそのまま残る、JICP の形です。 */
private[delivery] object KeptLog {

  final case class Entry(id: String, receiver: AgentId, message: AclMessage)

  private val codec: Codec[(AgentId, AclMessage)] =
    LeapAgent.codec :: MessageCodecs.codec

  def kept(entry: Entry): Seq[String] =
    Seq(
      "kept",
      entry.id,
      codec.encode((entry.receiver, entry.message)).require.toBase64
    )

  /** 送り直すので、取り出したものです。 */
  def sent(entries: Seq[Entry]): Seq[String] =
    "sent" +: entries.map(_.id)

  def replay(changes: Seq[Seq[String]]): Seq[Entry] =
    changes.foldLeft[Vector[Entry]](Vector.empty)((entries, change) => {
      change match {
        case Seq("kept", id, data) => entries ++ read(id, data)
        case "sent" +: ids         =>
          val gone = ids.toSet
          entries.filterNot(entry => gone.contains(entry.id))
        case _ => entries
      }
    })

  private def read(id: String, data: String): Option[Entry] =
    BitVector
      .fromBase64(data)
      .flatMap(codec.decodeValue(_).toOption)
      .map((receiver, message) => Entry(id, receiver, message))
}
