package io.github.kijuky.jade.zio.mtp

import io.github.kijuky.jade.common.local.IntraPlatform
import io.github.kijuky.jade.common.local.PlatformEvent
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.ClassName
import io.github.kijuky.jade.common.model.ContainerName
import io.github.kijuky.jade.common.model.TransportAddress
import io.github.kijuky.jade.zio.Observer
import zio.Task
import zio.UIO
import zio.ZIO

import scala.concurrent.Future

/** MTP を足し、やめて、ほかのコンテナーと監視ツールに通知します。通知し終えると完了します。
  *
  * @param inbound 足した MTP に届いたメッセージと、その宛先を渡します
  */
private[zio] final class MtpInstaller(
    mtps: Mtps,
    observer: Observer,
    intra: Option[IntraPlatform],
    inbound: (AclMessage, Seq[AgentId]) => UIO[Unit]
) {

  /** クラス名で指定された MTP を足します。 */
  def install(
      className: ClassName,
      address: TransportAddress
  ): Task[TransportAddress] =
    mtps.named(className, address).flatMap(install(_, Some(address)))

  /** @param asked 頼まれたアドレスです */
  def install(
      provider: MtpProvider,
      asked: Option[TransportAddress]
  ): Task[TransportAddress] =
    available
      .zipRight(mtps.install(provider, asked, inbound))
      .tap(address => {
        val container = intra.fold(ContainerName.Main)(_.name)
        ZIO.foreachDiscard(intra)(found => told(found.mtpInstalled(address))) *>
          observer.publish(PlatformEvent.MtpAdded(address, container))
      })

  // FrontEnd は待ち受けません
  private def available: Task[Unit] =
    ZIO
      .fail(
        UnsupportedOperationException("MTPs are not available in a front end")
      )
      .unless(intra.forall(_.gateway.isEmpty))
      .unit

  def uninstall(address: TransportAddress): UIO[Boolean] =
    mtps
      .remove(address)
      .tap(ZIO.foreachDiscard(_)(removed => {
        val event = PlatformEvent.MtpRemoved(removed, ContainerName.Main)
        intra.fold(observer.publish(event))(found => {
          told(found.mtpRemoved(removed))
        })
      }))
      .map(_.isDefined)

  // 通知できなくても、足すことや、やめることは取り消しません
  private def told(notice: => Future[Unit]): UIO[Unit] =
    ZIO.fromFuture(_ => notice).ignoreLogged
}
