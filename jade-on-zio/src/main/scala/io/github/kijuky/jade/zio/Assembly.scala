package io.github.kijuky.jade.zio

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Host
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.common.ams.AmsRegistry
import io.github.kijuky.jade.common.jicp.protocol.ContainerId
import io.github.kijuky.jade.common.local.IntraPlatform
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.AgentName
import io.github.kijuky.jade.common.model.ContainerName
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.common.model.PlatformName
import io.github.kijuky.jade.common.model.TransportAddress
import io.github.kijuky.jade.zio.agents.AgentControl
import io.github.kijuky.jade.zio.agents.Directory
import io.github.kijuky.jade.zio.agents.Management
import io.github.kijuky.jade.zio.delivery.Outboxes
import io.github.kijuky.jade.zio.delivery.Router
import io.github.kijuky.jade.zio.mtp.HttpPost
import io.github.kijuky.jade.zio.mtp.HttpReceiver
import zio.Promise
import zio.Scope
import zio.Task
import zio.UIO
import zio.ZIO

/** コンテナーを組み立てます。 */
private[zio] object Assembly {

  /** 1 つのコンテナーだけのプラットフォームです。AMS と DF を起動します。`at` が無ければ待ち受けません。 */
  def standalone(
      name: PlatformName,
      at: Option[Endpoint],
      security: Security
  ): ZIO[Scope, Throwable, ZioPlatform] =
    for {
      residents <- Residents.make
      routed <- Promise.make[Nothing, Router]
      addresses <- ZIO.foreach(at.toSeq)(http(_, security, routed))
      platform <- assemble(name, addresses, security, residents, None)
      _ <- routed.succeed(platform.router)
      _ <- services(platform, at.fold(Host.Loopback)(_.host))
    } yield platform

  /** HTTP の MTP の受け口です。届いたメッセージは、できあがった `routed` で配ります。 */
  def http(
      at: Endpoint,
      security: Security,
      routed: Promise[Nothing, Router]
  ): ZIO[Scope, Throwable, TransportAddress] =
    HttpReceiver.bind(
      at,
      security,
      (message, to) => routed.await.flatMap(_.deliver(message, to))
    )

  // 後から足した終了処理が先に動くので、エージェントは待ち受けより先に止まります
  def assemble(
      name: PlatformName,
      addresses: Seq[TransportAddress],
      security: Security,
      residents: Residents,
      intra: Option[IntraPlatform]
  ): ZIO[Scope, Nothing, ZioPlatform] =
    for {
      scope <- ZIO.scope
      _ <- ZIO.addFinalizer(residents.stopAll)
      outboxes <- Outboxes.make(scope)
      ams = AgentId(s"${AgentName.Ams}@$name", addresses)
      elsewhere = intra.map(sendThrough)
      router =
        Router(
          name,
          ams,
          deliverLocally(residents),
          elsewhere,
          HttpPost(security.mtp),
          outboxes
        )
    } yield ZioPlatform(name, addresses, residents, router, intra, scope)

  // このコンテナーに居ない宛先は、参加しているプラットフォームの、ほかのコンテナーへ送ります
  private def sendThrough(
      intra: IntraPlatform
  )(message: AclMessage, to: AgentId): UIO[Unit] =
    ZIO.succeed(intra.send(message, to))

  /** このコンテナーのエージェントに渡します。居なければ `false` です。 */
  def deliverLocally(
      residents: Residents
  )(localName: LocalName, message: AclMessage): UIO[Boolean] =
    residents
      .find(localName)
      .flatMap(_.fold(ZIO.succeed(false))(_.mailbox.offer(message).as(true)))

  // AMS と DF を起動します。DF の検索は 100 件までです
  private def services(platform: ZioPlatform, host: Host): Task[Unit] = {
    val control =
      new AgentControl {
        val container: ContainerId = ContainerId(ContainerName.Main, host)
        def id(name: LocalName): AgentId = AgentId(s"$name@${platform.name}")
        def names: UIO[Seq[String]] = platform.agentNames
        def spawn(name: LocalName, agent: ZioAgent): Task[AgentId] =
          platform.spawn(name, agent)
        def kill(name: LocalName): UIO[Boolean] = platform.kill(name)
      }
    val address = platform.addresses.headOption.getOrElse(TransportAddress(""))
    val registry = AmsRegistry(platform.name, address, (_, _, _) => true)
    val ams = Management(registry, control, getClass.getClassLoader)
    platform.spawn(LocalName(AgentName.Ams), ams.agent) *>
      platform.spawn(Directory.localName, Directory.agent(100)).unit
  }
}
