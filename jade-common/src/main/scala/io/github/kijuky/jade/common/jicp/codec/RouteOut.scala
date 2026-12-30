package io.github.kijuky.jade.common.jicp.codec

import io.github.kijuky.jade.common.jicp.protocol.Value
import io.github.kijuky.jade.common.local.LocalAgents
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.TransportAddress
import scodec.bits.ByteVector

/** ほかのコンテナーの代わりに、このコンテナーの MTP で、別のプラットフォームへ送ります。 */
private[jade] object RouteOut {

  def serve(
      envelope: Value.Envelope,
      payload: ByteVector,
      receiver: AgentId,
      address: TransportAddress,
      local: LocalAgents
  ): Unit =
    MessageCodecs
      .message(envelope, payload)
      .toEither
      .fold(
        problem => local.warn(s"cannot read a message: $problem"),
        local.routeOut(_, receiver.copy(addresses = Seq(address)))
      )
}
