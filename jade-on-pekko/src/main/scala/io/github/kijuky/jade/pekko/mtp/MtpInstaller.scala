package io.github.kijuky.jade.pekko.mtp

import io.github.kijuky.jade.common.local.IntraPlatform
import io.github.kijuky.jade.common.local.LocalAgents
import io.github.kijuky.jade.common.local.PlatformEvent
import io.github.kijuky.jade.common.model.ClassName
import io.github.kijuky.jade.common.model.ContainerName
import io.github.kijuky.jade.common.model.TransportAddress

import scala.concurrent.ExecutionContext
import scala.concurrent.Future

/** MTP を足し、やめて、ほかのコンテナーと監視ツールに通知します。通知し終えると完了します。 */
private[pekko] final class MtpInstaller(
    mtps: Mtps,
    local: LocalAgents,
    intra: Option[IntraPlatform]
)(using ExecutionContext) {

  /** @param asked 頼まれたアドレスです */
  def install(
      provider: MtpProvider,
      asked: Option[TransportAddress]
  ): Future[TransportAddress] =
    available
      .flatMap(_ => mtps.install(provider, asked))
      .flatMap(address => {
        local.publish(PlatformEvent.MtpAdded(address, ContainerName.Main))
        intra
          .fold(Future.unit)(_.mtpInstalled(address))
          .map(_ => address)
      })

  // FrontEnd は待ち受けません
  private def available: Future[Unit] =
    if (intra.forall(_.gateway.isEmpty)) Future.unit
    else
      Future.failed(
        UnsupportedOperationException("MTPs are not available in a front end")
      )

  /** クラス名で指定された MTP を足します。 */
  def install(
      className: ClassName,
      address: TransportAddress
  ): Future[TransportAddress] =
    mtps
      .named(className, address)
      .flatMap(install(_, Some(address)))

  def uninstall(address: TransportAddress): Future[Boolean] =
    mtps
      .remove(address)
      .flatMap(_.fold(Future.successful(false))(report(_).map(_ => true)))

  private def report(removed: TransportAddress): Future[Unit] =
    intra.fold(
      Future(
        local.publish(PlatformEvent.MtpRemoved(removed, ContainerName.Main))
      )
    )(_.mtpRemoved(removed))
}
