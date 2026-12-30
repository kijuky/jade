package io.github.kijuky.jade.pekko.mtp

import io.github.kijuky.jade.common.model.TransportAddress

/** クラス名を指定して足せる MTP です。引数の無いコンストラクターを持つクラスにします。
  *
  * JADE の管理画面や、ほかのエージェントの install-mtp で、このクラスの名前を指定します。
  */
trait MtpFactory {

  /** @param address 依頼にある、待ち受けるアドレスです。空なら、選んでかまいません */
  def at(address: TransportAddress): MtpProvider
}
