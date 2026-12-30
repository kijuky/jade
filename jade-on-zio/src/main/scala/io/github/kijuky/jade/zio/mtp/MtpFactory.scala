package io.github.kijuky.jade.zio.mtp

import io.github.kijuky.jade.common.model.TransportAddress

/** install-mtp で、クラス名を指定して足せる MTP です。クラスには、引数の無いコンストラクターを用意します。 */
trait MtpFactory {

  /** `address` で待ち受ける MTP の作り方です。`address` が空なら、選んでかまいません。 */
  def at(address: TransportAddress): MtpProvider
}
