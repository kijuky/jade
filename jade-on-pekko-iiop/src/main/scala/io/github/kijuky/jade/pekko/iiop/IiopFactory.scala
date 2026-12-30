package io.github.kijuky.jade.pekko.iiop

import io.github.kijuky.jade.common.local.MtpRequest
import io.github.kijuky.jade.common.model.TransportAddress
import io.github.kijuky.jade.pekko.mtp.MtpFactory
import io.github.kijuky.jade.pekko.mtp.MtpProvider

/** install-mtp で指定できる IIOP の MTP です。アドレスは、`corbaloc::ホスト:ポート/` か、空にします。 */
final class IiopFactory extends MtpFactory {
  override def at(address: TransportAddress): MtpProvider =
    Iiop.at(MtpRequest.endpoint(address))
}
