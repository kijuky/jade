package io.github.kijuky.jade.pekko

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.security.Transport
import org.apache.pekko.actor.typed.ActorSystem
import org.apache.pekko.stream.scaladsl.Source
import org.apache.pekko.stream.scaladsl.Tcp

import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import scala.concurrent.Future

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

  private[pekko] def satisfies(transport: Transport): Boolean =
    transport match {
      case Transport.Unprotected => true
      case Transport.MutualTls   =>
        containers.isDefined && requireClientCertificate
    }

  /** `containers` があれば TLS で待ち受けます。 */
  private[pekko] def listen(at: Endpoint)(using
      system: ActorSystem[?]
  ): Source[Tcp.IncomingConnection, Future[Tcp.ServerBinding]] = {
    val host = at.host.value
    val port = at.port.number
    containers.fold(Tcp(system).bind(host, port))(context => {
      Tcp(system).bindWithTls(host, port, () => engine(context, false))
    })
  }

  private[pekko] def engine(context: SSLContext, client: Boolean): SSLEngine = {
    val engine = context.createSSLEngine()
    engine.setUseClientMode(client)
    if (!client) engine.setNeedClientAuth(requireClientCertificate)
    engine
  }
}

object Security {

  private[pekko] val NeedsMutualTls =
    "permissions need mutual TLS between containers; " +
      "use Transport.Unprotected only on a trusted network"

  /** 暗号化しません。 */
  val none: Security = Security(None, None, false)
}
