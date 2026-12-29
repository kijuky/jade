// Written with reference to JADE 4.6.0. Notice added on 2026-12-29.
// Copyright (C) 2000 CSELT S.p.A. and Telecom Italia S.p.A. (JADE), 2026 kijuky. LGPL 2.1.

package io.github.kijuky.jade.common.jicp.replication

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Host
import io.github.kijuky.jade.common.jicp.protocol.ContainerId
import io.github.kijuky.jade.common.jicp.protocol.NodeRef
import io.github.kijuky.jade.common.jicp.protocol.PlatformCommand
import io.github.kijuky.jade.common.jicp.protocol.Value
import io.github.kijuky.jade.common.jicp.protocol.Verb
import io.github.kijuky.jade.common.jicp.registry.ContainerRegistry
import io.github.kijuky.jade.common.jicp.registry.Services
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.ContainerName
import io.github.kijuky.jade.common.model.PlatformName

import scala.concurrent.ExecutionContext
import scala.concurrent.Future

/** 予備に、今の状態を知らせます。
  *
  * @param nodes 予備のノードです
  */
private[jade] final class ReplicaBriefing(
    platformName: PlatformName,
    host: Host,
    registry: ContainerRegistry,
    link: ReplicaLink,
    nodes: () => Seq[NodeRef]
)(using ExecutionContext) {

  // 予備に、動いているエージェントと居場所を知らせます
  def fill(name: ContainerName): Future[Unit] =
    registry
      .read(found => (found.locations.values.toSeq, found.routes))
      .flatMap((locations, routes) => {
        // 予備が名乗った名前で、後から参加したコンテナーと区別します
        val found = nodes().find(_.name == name)
        found
          .foreach(node => {
            routes.foreach((descriptor, container) => {
              link.send(
                node,
                Verb.MtpAdded,
                Value.Mtp(descriptor),
                Value.Container(ContainerId(container, host))
              )
            })
          })
        val agents =
          locations.map(found => AgentId(s"${found.agent}@$platformName"))
        val containers =
          locations.map(found => ContainerId(found.container, host))
        found
          .fold(Future.unit)(
            link.send(
              _,
              Verb.FillTable,
              Value.Agents(agents),
              Value.Containers(containers)
            )
          )
      })

  def description(node: NodeRef): Value =
    Value.NodeDescription(node, ContainerId(node.name, host), None)

  def joined(address: Endpoint, node: NodeRef): Future[Unit] = {
    val services =
      if (
        node.name.startsWith(ContainerName.Main) ||
        nodes().exists(_.name == node.name)
      )
        Services.mainDescriptions
      else Services.descriptions
    link.call(
      address,
      PlatformCommand.AddNode,
      description(node),
      services,
      Value.Flag(true)
    )
  }
}
