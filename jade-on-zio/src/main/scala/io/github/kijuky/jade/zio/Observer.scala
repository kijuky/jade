package io.github.kijuky.jade.zio

import io.github.kijuky.jade.common.Host
import io.github.kijuky.jade.common.ams.Origins
import io.github.kijuky.jade.common.ams.observation.Introspection
import io.github.kijuky.jade.common.delivery.Outboxes as Ordered
import io.github.kijuky.jade.common.local.PlatformEvent
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.ContainerName
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.common.model.PlatformName
import io.github.kijuky.jade.zio.delivery.Router
import io.github.kijuky.jade.zio.jicp.ZioEngine
import zio.Promise
import zio.UIO
import zio.ZIO

/** このコンテナーで起きた出来事を、監視の道具（RMA、Sniffer、Introspector）に知らせます。
  *
  * @param introspection AMS を購読した道具と、エージェントを見ている道具に知らせます
  * @param origins create-agent で作ったエージェントの、クラス名と引数です
  */
private[zio] final class Observer(
    val introspection: Introspection,
    val origins: Origins
) {

  def publish(event: PlatformEvent): UIO[Unit] =
    ZIO.succeed({
      origins.observe(event)
      introspection.publish(event)
    })

  /** `container` が無ければ、メインコンテナーで生まれたエージェントです。 */
  def born(localName: LocalName, container: Option[ContainerName]): UIO[Unit] =
    publish(
      PlatformEvent.AgentBorn(
        localName,
        container.getOrElse(ContainerName.Main)
      )
    )

  def paused(localName: LocalName, on: Boolean): UIO[Unit] =
    publish(
      if (on) PlatformEvent.AgentSuspended(localName)
      else PlatformEvent.AgentResumed(localName)
    )

  /** メッセージの出来事です。道具への知らせそのものは、知らせません。 */
  def observed(event: PlatformEvent, message: AclMessage): UIO[Unit] =
    publish(event).when(message.ontology != Introspection.Ontology).unit
}

private[zio] object Observer {

  /** 道具への知らせは、できあがる `routed` で、起きた順に送ります。 */
  def make(
      name: PlatformName,
      host: Host,
      routed: Promise[Nothing, Router],
      engine: ZioEngine
  ): Observer = {
    val ordered = Ordered(engine)
    val loader = getClass.getClassLoader
    val introspection =
      Introspection(
        name,
        host,
        message => {
          ordered.execute("introspection", engine.warn)(() => {
            engine.future(routed.await.flatMap(_.route(message)))
          })
        }
      )
    Observer(introspection, Origins(ZioAgentProvider.provides(_, loader)))
  }
}
