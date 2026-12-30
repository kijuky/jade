package io.github.kijuky.jade.pekko.mtp

import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.common.local.MtpRequest
import io.github.kijuky.jade.common.local.NamedClass
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.ClassName
import io.github.kijuky.jade.common.model.TransportAddress
import io.github.kijuky.jade.pekko.assembly.Scope
import org.apache.pekko.actor.typed.ActorSystem

import java.time.Clock
import java.util.concurrent.atomic.AtomicReference
import scala.concurrent.ExecutionContext
import scala.concurrent.Future

/** プラットフォームに足した MTP の集まりです。 */
private[pekko] final class Mtps(
    inbound: (AclMessage, Seq[AgentId]) => Unit,
    warn: String => Unit,
    security: Security
)(using scope: Scope, clock: Clock) {
  private given system: ActorSystem[?] = scope.system
  private given ExecutionContext = system.executionContext

  private val installed = AtomicReference(Vector.empty[Mtps.Installed])

  /** @param asked 頼まれたアドレスです。[[remove]] は、このアドレスでもできます */
  def install(
      provider: MtpProvider,
      asked: Option[TransportAddress]
  ): Future[TransportAddress] =
    provider
      .open(MtpContext(inbound, warn, system, scope.materializer, clock))
      .map((mtp, address) => {
        installed.updateAndGet(_ :+ Mtps.Installed(mtp, address, asked))
        address
      })

  /** クラス名で指定された MTP の作り方です。 */
  def named(
      className: ClassName,
      address: TransportAddress
  ): Future[MtpProvider] =
    Future(className match {
      case MtpRequest.Http =>
        Some(HttpMtp(MtpRequest.endpoint(address), security))
      case _ =>
        val actual =
          if (className == MtpRequest.Iiop) Mtps.IiopFactory else className
        NamedClass
          .create(
            actual,
            system.dynamicAccess.classLoader,
            classOf[MtpFactory]
          )
          .map(_.at(address))
    }).map(_.getOrElse(sys.error(s"cannot use $className at $address")))

  /** `address` の MTP を閉じて、相手に通知していたアドレスを返します。 */
  def remove(address: TransportAddress): Future[Option[TransportAddress]] =
    installed
      .getAndUpdate(_.filterNot(_.at(address)))
      .find(_.at(address))
      .fold(Future.successful(None))(found => {
        found.mtp.close().map(_ => Some(found.address))
      })

  /** `addresses` に送れる MTP があれば、それで送ります。無ければ `false` です。 */
  def send(addresses: Seq[TransportAddress], to: AgentId, message: AclMessage)(
      onFailure: String => Unit
  ): Boolean =
    installed
      .get()
      .map(_.mtp)
      .map(mtp => (mtp, addresses.filter(mtp.handles)))
      .find((_, usable) => usable.nonEmpty)
      .fold(false)((mtp, usable) => {
        mtp.send(usable, to, message)(onFailure)
        true
      })

  def close(): Future[Unit] =
    Future.traverse(installed.get())(_.mtp.close()).map(_ => ())
}

private[pekko] object Mtps {
  private val IiopFactory =
    ClassName("io.github.kijuky.jade.pekko.iiop.IiopFactory")

  private final case class Installed(
      mtp: Mtp,
      address: TransportAddress,
      asked: Option[TransportAddress]
  ) {
    def at(wanted: TransportAddress): Boolean =
      address == wanted || asked.contains(wanted)
  }
}
