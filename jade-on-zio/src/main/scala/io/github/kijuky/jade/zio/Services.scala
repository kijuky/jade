package io.github.kijuky.jade.zio

import io.github.kijuky.jade.common.Host
import io.github.kijuky.jade.common.ams.AgentPlacement
import io.github.kijuky.jade.common.ams.JadeManagement
import io.github.kijuky.jade.common.model.AgentName
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.common.model.TransportAddress
import io.github.kijuky.jade.common.security.Guard
import io.github.kijuky.jade.zio.agents.Directory
import io.github.kijuky.jade.zio.agents.Management
import io.github.kijuky.jade.zio.jicp.ContainerAgents
import io.github.kijuky.jade.zio.jicp.ZioEngine
import zio.Task

import scala.concurrent.ExecutionContext
import scala.concurrent.Future

/** FIPA のプラットフォームに要る、AMS と DF です。 */
private[zio] object Services {

  /** AMS と DF を起動します。DF の検索は 100 件までです。`guard` があれば、AMS への依頼の権限を確かめます。 */
  def start(
      platform: ZioPlatform,
      host: Host,
      guard: Option[Guard],
      engine: ZioEngine
  ): Task[Unit] = {
    given ExecutionContext = engine.executionContext
    val address = platform.addresses.headOption.getOrElse(TransportAddress(""))
    val placement =
      AgentPlacement(
        platform.name,
        host,
        () => engine.future(platform.platformNames),
        platform.intra.flatMap(_.admin)
      )
    val management =
      JadeManagement(
        placement,
        Future.successful(ContainerAgents.Control(platform, engine)),
        platform.observer.introspection,
        platform.observer.origins,
        guard
      )
    val names = platform.platformNames.map(_.map(_.toString))
    val ams = Management(platform.name, address, names, management)
    platform.spawn(LocalName(AgentName.Ams), ams.agent) *>
      platform.spawn(
        Directory.localName,
        Directory.agent(platform.directory, 100)
      ).unit
  }
}
