package io.github.kijuky.jade.pekko.mtp

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.TransportAddress
import io.github.kijuky.jade.pekko.assembly.Scope
import io.github.kijuky.jade.pekko.http.HttpTransport

import java.time.Clock
import scala.concurrent.ExecutionContext
import scala.concurrent.Future

/** 後から足す、HTTP の待ち受けです。送るのは、プラットフォームの HTTP の MTP です。 */
private[mtp] final class HttpMtp private (transport: HttpTransport)
    extends Mtp {
  override def handles(address: TransportAddress): Boolean = false

  override def send(
      addresses: Seq[TransportAddress],
      to: AgentId,
      message: AclMessage
  )(onFailure: String => Unit): Unit =
    onFailure("this MTP only receives")

  override def close(): Future[Unit] = transport.close()
}

private[mtp] object HttpMtp {

  def apply(at: Endpoint, security: Security)(using
      Scope,
      Clock
  ): MtpProvider =
    context => {
      HttpTransport
        .bind(at, context.inbound, context.warn, security)
        .map(opened => (new HttpMtp(opened), opened.address))(using
          ExecutionContext.parasitic
        )
    }
}
