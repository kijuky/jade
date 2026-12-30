package io.github.kijuky.jade.zio.iiop

import io.github.kijuky.jade.common.local.MtpRequest
import io.github.kijuky.jade.common.model.TransportAddress
import io.github.kijuky.jade.zio.mtp.MtpFactory
import io.github.kijuky.jade.zio.mtp.MtpProvider

/** jade-on-pekko-iiop の `IiopFactory` と同じ、install-mtp で指定できる IIOP の MTP です。 */
final class IiopFactory extends MtpFactory {
  def at(address: TransportAddress): MtpProvider =
    Iiop.at(MtpRequest.endpoint(address))
}
