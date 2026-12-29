package io.github.kijuky.jade.common

import io.github.kijuky.jade.common.security.Transport

import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine

/** 通信の暗号化と、証明書による相手の確認です。
  *
  * @param mtp HTTP の MTP を HTTPS にします
  * @param containers コンテナー間の通信を TLS にします。JADE の JICPSPeer と通信できます。
  *   JADE と同じく、相手のホスト名は照合せず、信頼する証明書かどうかで確かめます
  * @param requireClientCertificate 接続してくる相手にも、信頼する証明書を求めます
  */
final case class Security(
    mtp: Option[SSLContext],
    containers: Option[SSLContext],
    requireClientCertificate: Boolean
) {

  private[jade] def satisfies(transport: Transport): Boolean =
    transport match {
      case Transport.Unprotected => true
      case Transport.MutualTls   =>
        containers.isDefined && requireClientCertificate
    }

  private[jade] def engine(context: SSLContext, client: Boolean): SSLEngine = {
    val engine = context.createSSLEngine()
    engine.setUseClientMode(client)
    if (!client) engine.setNeedClientAuth(requireClientCertificate)
    engine
  }
}

object Security {

  private[jade] val NeedsMutualTls =
    "permissions need mutual TLS between containers; " +
      "use Transport.Unprotected only on a trusted network"

  /** 暗号化しません。 */
  val none: Security = Security(None, None, false)
}
