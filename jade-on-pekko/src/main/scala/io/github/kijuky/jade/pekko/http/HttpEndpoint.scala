package io.github.kijuky.jade.pekko.http

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.TransportAddress

import scala.concurrent.Future

/** プラットフォームの HTTP の MTP です。 */
private[pekko] trait HttpEndpoint {

  /** ほかのプラットフォームがメッセージを送ってくる URL です。 */
  def address: TransportAddress

  /** `urls` を順に試し、どれにも送れなければ、理由を `onFailure` に渡します。 */
  def send(urls: Seq[TransportAddress], to: AgentId, message: AclMessage)(
      onFailure: String => Unit
  ): Unit

  def close(): Future[Unit]
}

private[pekko] object HttpEndpoint {

  /** 待ち受けず、プラットフォームの `address` を名乗るだけのものです。送るのは、ほかのコンテナーです。 */
  def elsewhere(at: TransportAddress): HttpEndpoint =
    new HttpEndpoint {
      override val address: TransportAddress = at

      override def send(
          urls: Seq[TransportAddress],
          to: AgentId,
          message: AclMessage
      )(onFailure: String => Unit): Unit =
        onFailure("no HTTP in this container")

      override def close(): Future[Unit] = Future.unit
    }
}
