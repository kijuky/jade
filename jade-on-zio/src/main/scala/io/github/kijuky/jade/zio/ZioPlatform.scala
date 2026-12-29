package io.github.kijuky.jade.zio

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Host
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.common.ams.AmsRegistry
import io.github.kijuky.jade.common.jicp.protocol.ContainerId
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

/** ZIO の上で動く、FIPA のプラットフォームです。1 つのコンテナーで、ほかのプラットフォームとは HTTP の MTP で通信します。
  *
  * エージェントは、プラットフォームの `Scope` に結んだファイバーで動きます。`Scope` を閉じると、すべてのエージェントが止まります。
  */
final class ZioPlatform private (
    val name: PlatformName,
    val addresses: Seq[TransportAddress],
    residents: Residents,
    private val router: Router,
    scope: Scope
) {

  /** このプラットフォームの `localName` のエージェントの ID です。アドレスは、ほかのプラットフォームから届けるための MTP のアドレスです。 */
  def agentId(localName: LocalName): AgentId =
    AgentId(s"$localName@$name", addresses)

  /** `localName` で `agent` を起動します。名前が使われていれば失敗します。 */
  def spawn(localName: LocalName, agent: ZioAgent): Task[AgentId] =
    for {
      _ <-
        ZIO.when(localName.isEmpty)(
          ZIO.fail(IllegalArgumentException("the agent name is empty"))
        )
      mailbox <- Mailbox.make
      stop <- Promise.make[Nothing, Unit]
      resident = Resident(mailbox, stop)
      claimed <- residents.claim(localName, resident)
      _ <-
        ZIO.unless(claimed)(
          ZIO.fail(IllegalArgumentException(s"$localName is already used"))
        )
      id = agentId(localName)
      context = AgentContext(id, mailbox, router.route)
      _ <-
        ZIO
          .scoped(agent.run(context))
          .raceFirst(stop.await)
          .tapErrorCause(ZIO.logErrorCause(s"agent ${id.name} failed", _))
          .ensuring(residents.release(localName, resident))
          .forkIn(scope)
    } yield id

  /** `localName` のエージェントを止めます。居なければ `false` です。 */
  def kill(localName: LocalName): UIO[Boolean] =
    residents
      .find(localName)
      .flatMap(_.fold(ZIO.succeed(false))(_.stop.succeed(())))

  /** 動いているエージェントの名前です。 */
  def agentNames: UIO[Seq[String]] =
    residents.names

  // AMS と DF を起動します。DF の検索は 100 件までです
  private def spawnServices(host: Host): Task[Unit] = {
    val control =
      new AgentControl {
        val container: ContainerId = ContainerId(ContainerName.Main, host)
        def id(name: LocalName): AgentId =
          AgentId(s"$name@${ZioPlatform.this.name}")
        def names: UIO[Seq[String]] = agentNames
        def spawn(name: LocalName, agent: ZioAgent): Task[AgentId] =
          ZioPlatform.this.spawn(name, agent)
        def kill(name: LocalName): UIO[Boolean] = ZioPlatform.this.kill(name)
      }
    val registry =
      AmsRegistry(
        name,
        addresses.headOption.getOrElse(TransportAddress("")),
        (_, _, _) => true
      )
    val ams = Management(registry, control, getClass.getClassLoader)
    spawn(LocalName(AgentName.Ams), ams.agent) *>
      spawn(Directory.localName, Directory.agent(100)).unit
  }

  /** エージェントの外から送ります。送り主は、メッセージに書いたままです。 */
  def send(message: AclMessage): UIO[Unit] =
    router.route(message)
}

object ZioPlatform {

  /** `at` で HTTP の MTP を待ち受けるプラットフォームを起動します。ポートが `Port.Any` なら、空いているポートを使います。
    *
    * 返る `ZioPlatform` は `Scope` の中で使います。`Scope` を閉じると、エージェントを止め、待ち受けもやめます。
    */
  def start(
      name: PlatformName,
      at: Endpoint
  ): ZIO[Scope, Throwable, ZioPlatform] =
    start(name, at, Security.none)

  /** 通信を暗号化します。`security.mtp` があれば、HTTPS で待ち受け、HTTPS の相手もそれで確かめます。 */
  def start(
      name: PlatformName,
      at: Endpoint,
      security: Security
  ): ZIO[Scope, Throwable, ZioPlatform] =
    for {
      routed <- Promise.make[Nothing, Router]
      address <-
        HttpReceiver.bind(
          at,
          security,
          (message, to) => routed.await.flatMap(_.deliver(message, to))
        )
      platform <- assemble(name, Seq(address), security)
      _ <- routed.succeed(platform.router)
      _ <- platform.spawnServices(at.host)
    } yield platform

  /** 待ち受けないプラットフォームです。ほかのプラットフォームへは送れますが、受け取れません。同じ JVM の中だけで使うときや、テストに使います。 */
  def local(name: PlatformName): ZIO[Scope, Throwable, ZioPlatform] =
    assemble(name, Nil, Security.none).tap(_.spawnServices(Host.Loopback))

  // 後から足した終了処理が先に動くので、エージェントは待ち受けより先に止まります
  private def assemble(
      name: PlatformName,
      addresses: Seq[TransportAddress],
      security: Security
  ): ZIO[Scope, Nothing, ZioPlatform] =
    for {
      scope <- ZIO.scope
      residents <- Residents.make
      _ <- ZIO.addFinalizer(residents.stopAll)
      outboxes <- Outboxes.make(scope)
      ams = AgentId(s"${AgentName.Ams}@$name", addresses)
      router =
        Router(
          name,
          ams,
          deliverLocally(residents),
          HttpPost(security.mtp),
          outboxes
        )
    } yield ZioPlatform(name, addresses, residents, router, scope)

  private def deliverLocally(
      residents: Residents
  )(localName: LocalName, message: AclMessage): UIO[Boolean] =
    residents
      .find(localName)
      .flatMap(_.fold(ZIO.succeed(false))(_.mailbox.offer(message).as(true)))
}
