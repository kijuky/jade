package jade.imtp.leap.http

import jade.imtp.leap.JICP.Connection
import jade.mtp.TransportAddress

/** 証明書で相手を確かめる HTTPS で、BackEnd につなぐ FrontEnd の接続の管理です。
  *
  * JADE の `HTTPFESDispatcher` は、今の Java が無効にしている、匿名の暗号方式だけを使います。
  */
class CertifiedDispatcher extends HTTPFEDispatcher {

  override protected def getConnection(address: TransportAddress): Connection =
    new HTTPClientConnection(address) {
      override protected def getProtocol: String = "https://"
    }
}
