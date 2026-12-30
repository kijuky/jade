package io.github.kijuky.jade.zio.mtp

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.common.local.IntraPlatform
import io.github.kijuky.jade.common.local.MtpRequest
import io.github.kijuky.jade.common.local.NamedClass
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.ClassName
import io.github.kijuky.jade.common.model.TransportAddress
import io.github.kijuky.jade.zio.Observer
import zio.Exit
import zio.Promise
import zio.Ref
import zio.Scope
import zio.Task
import zio.UIO
import zio.ZEnvironment
import zio.ZIO

import java.io.IOException

/** プラットフォームの MTP の集まりです。HTTP に、後から足せます。
  *
  * @param scope 足した MTP の待ち受けは、これを閉じるとやめます
  */
private[zio] final class Mtps private (
    http: Mtp,
    installed: Ref[Vector[Mtps.Installed]],
    security: Security,
    scope: Scope
) {

  /** MTP を足して、相手に通知するアドレスを返します。始められなければ、途中まで作ったものを残しません。
    *
    * 足し終える前に届いたメッセージは、返事も同じ MTP で送れるように、足し終えるまで待たせます。
    *
    * @param asked 頼まれたアドレスです。[[remove]] は、このアドレスでもできます
    */
  def install(
      provider: MtpProvider,
      asked: Option[TransportAddress],
      inbound: (AclMessage, Seq[AgentId]) => UIO[Unit]
  ): Task[TransportAddress] =
    for {
      ready <- Promise.make[Nothing, Unit]
      own <- scope.fork
      opened <-
        provider
          .open((message, to) => ready.await *> inbound(message, to))
          .provideEnvironment(ZEnvironment(own))
          .onError(cause => ready.interrupt *> own.close(Exit.failCause(cause)))
      (mtp, address) = opened
      _ <- installed.update(_ :+ Mtps.Installed(mtp, address, asked, own))
      _ <- ready.succeed(())
    } yield address

  /** ほかのコンテナーと監視ツールに通知しながら、足し、やめます。 */
  def installer(
      observer: Observer,
      intra: Option[IntraPlatform],
      inbound: (AclMessage, Seq[AgentId]) => UIO[Unit]
  ): MtpInstaller =
    MtpInstaller(this, observer, intra, inbound)

  /** クラス名で指定された MTP の作り方です。 */
  def named(
      className: ClassName,
      address: TransportAddress
  ): Task[MtpProvider] =
    ZIO
      .attempt(className match {
        case MtpRequest.Http => Some(listening(MtpRequest.endpoint(address)))
        case _               =>
          val actual =
            if (className == MtpRequest.Iiop) Mtps.IiopFactory else className
          val loader = getClass.getClassLoader
          NamedClass
            .create(actual, loader, classOf[MtpFactory])
            .map(_.at(address))
      })
      .someOrFail(
        IllegalArgumentException(s"cannot use $className at $address")
      )

  // 送るのは、プラットフォームの HTTP の MTP です
  private def listening(at: Endpoint): MtpProvider =
    inbound => HttpReceiver.bind(at, security, inbound).map(http -> _)

  /** `address` の MTP を閉じて、相手に通知していたアドレスを返します。 */
  def remove(address: TransportAddress): UIO[Option[TransportAddress]] =
    installed
      .modify(all => (all.find(_.at(address)), all.filterNot(_.at(address))))
      .flatMap(ZIO.foreach(_)(found => {
        found.scope.close(Exit.unit).as(found.address)
      }))

  /** `address` に送れる MTP で送ります。無ければ失敗します。 */
  def send(
      address: TransportAddress,
      to: AgentId,
      message: AclMessage
  ): Task[Unit] =
    installed
      .modify(all => (all, all))
      .flatMap(all => {
        (http +: all.map(_.mtp)).find(_.handles(address))
          .fold(ZIO.fail(IOException("no MTP for this address")))(
            _.send(address, to, message)
          )
      })
}

private[zio] object Mtps {
  private val IiopFactory =
    ClassName("io.github.kijuky.jade.zio.iiop.IiopFactory")

  private final case class Installed(
      mtp: Mtp,
      address: TransportAddress,
      asked: Option[TransportAddress],
      scope: Scope.Closeable
  ) {
    def at(wanted: TransportAddress): Boolean =
      address == wanted || asked.contains(wanted)
  }

  /** HTTP だけを持つ集まりです。 */
  def make(security: Security): ZIO[Scope, Nothing, Mtps] =
    for {
      scope <- ZIO.scopeWith(_.fork)
      installed <- Ref.make(Vector.empty[Installed])
    } yield Mtps(HttpPost(security.mtp), installed, security, scope)
}
