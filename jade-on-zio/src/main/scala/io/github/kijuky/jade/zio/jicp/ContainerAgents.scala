package io.github.kijuky.jade.zio.jicp

import io.github.kijuky.jade.common.local.AgentControl
import io.github.kijuky.jade.common.local.LocalAgents
import io.github.kijuky.jade.common.local.PlatformEvent
import io.github.kijuky.jade.common.local.Topics
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.ClassName
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.common.security.crypto.Keyring
import io.github.kijuky.jade.zio.Assembly
import io.github.kijuky.jade.zio.Residents
import io.github.kijuky.jade.zio.ZioAgentProvider
import io.github.kijuky.jade.zio.ZioPlatform
import zio.Duration
import zio.Promise
import zio.UIO
import zio.ZIO

import java.util.concurrent.atomic.AtomicReference
import scala.concurrent.Future

/** ほかのコンテナーから、このコンテナーのエージェントに配り、操作するための口です。
  *
  * プラットフォームは、メインコンテナーに参加してからできあがるので、できあがるまで `platform` で待ちます。
  * 分割コンテナーは、`adjust` で、エージェントの作成などを FrontEnd に回します。
  */
private[zio] final class ContainerAgents(
    present: Residents,
    keyring: AtomicReference[Option[Keyring]],
    platform: Promise[Nothing, ZioPlatform],
    http: String,
    engine: ZioEngine,
    adjust: AgentControl => AgentControl
) extends LocalAgents {
  val topics: Topics = Topics()

  def deliver(message: AclMessage, receiver: AgentId): Boolean =
    engine.now(
      Assembly.deliverLocally(present, keyring, bounce)(receiver, message)
    )

  private def bounce(
      message: AclMessage,
      receiver: AgentId,
      reason: String
  ): UIO[Unit] =
    platform.await.flatMap(_.router.bounce(message, receiver, reason))

  def undeliverable(
      message: AclMessage,
      receiver: AgentId,
      reason: String
  ): Unit = {
    engine.future(bounce(message, receiver, reason))
    ()
  }

  def warn(problem: String): Unit = {
    engine.warn(problem)
  }

  def residents: Seq[LocalName] =
    engine.now(present.names).map(LocalName.apply)

  // 監視の道具には、まだ知らせません
  def publish(event: PlatformEvent): Unit = ()

  def routeOut(message: AclMessage, receiver: AgentId): Unit = {
    engine.future(
      platform.await.flatMap(_.router.deliver(message, Seq(receiver)))
    )
    ()
  }

  def httpAddress: Future[String] =
    Future.successful(http)

  def control: Future[AgentControl] =
    engine.future(
      platform.await.map(found => {
        adjust(ContainerAgents.Control(found, engine))
      })
    )
}

private[zio] object ContainerAgents {

  /** メインコンテナーからの管理の命令を、このコンテナーのエージェントに反映します。 */
  private final class Control(platform: ZioPlatform, engine: ZioEngine)
      extends AgentControl {

    def kill(localName: LocalName): Future[Boolean] =
      engine.future(platform.kill(localName))

    def suspend(localName: LocalName): Future[Boolean] =
      engine.future(platform.suspend(localName, true))

    def resume(localName: LocalName): Future[Boolean] =
      engine.future(platform.suspend(localName, false))

    def create(
        localName: LocalName,
        className: ClassName,
        arguments: Seq[String]
    ): Future[Unit] =
      engine.future(
        ZIO
          .fromOption(
            ZioAgentProvider.create(
              className,
              arguments,
              getClass.getClassLoader
            )
          )
          .orElseFail(
            IllegalArgumentException(s"$className is not a ZioAgentProvider")
          )
          .flatMap(platform.spawn(localName, _))
          .unit
      )

    // 命令への応答を返してから、エージェントを止めて外れます。コンテナーの Scope は、作った側が閉じます
    def shutdown(): Unit = {
      engine.future(platform.depart.delay(Duration.fromSeconds(1)))
      ()
    }
  }
}
