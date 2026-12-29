// Written with reference to JADE 4.6.0. Notice added on 2026-12-29.
// Copyright (C) 2000 CSELT S.p.A. and Telecom Italia S.p.A. (JADE), 2026 kijuky. LGPL 2.1.

package io.github.kijuky.jade.pekko.jicp.replication

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Host
import io.github.kijuky.jade.common.jicp.protocol.ContainerId
import io.github.kijuky.jade.common.jicp.protocol.ManagerAddress
import io.github.kijuky.jade.common.jicp.protocol.MtpDescriptor
import io.github.kijuky.jade.common.jicp.protocol.NodeRef
import io.github.kijuky.jade.common.jicp.protocol.PlatformCommand
import io.github.kijuky.jade.common.jicp.protocol.ReplicationRequest
import io.github.kijuky.jade.common.jicp.protocol.Value
import io.github.kijuky.jade.common.jicp.protocol.Verb
import io.github.kijuky.jade.common.local.LocalAgents
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.ContainerName
import io.github.kijuky.jade.common.model.NodeId
import io.github.kijuky.jade.common.model.PlatformName
import io.github.kijuky.jade.common.model.TransportAddress
import io.github.kijuky.jade.pekko.jicp.codec.JicpTransport
import io.github.kijuky.jade.pekko.jicp.registry.ContainerRegistry
import org.apache.pekko.actor.typed.ActorSystem

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import scala.concurrent.ExecutionContext
import scala.concurrent.Future

/** JADE の予備のメインコンテナー（`-backupmain`）に、こちらの状態を写します。
  *
  * JADE の PlatformManager の複製と、MainReplicationService のうち、メインコンテナーの側の役目をします。
  * こちらが止まると、予備はここで知ったコンテナーを引き継ぎます。
  */
private[jicp] final class Replicas(
    platformName: PlatformName,
    host: Host,
    self: NodeRef,
    registry: ContainerRegistry,
    transport: JicpTransport,
    local: LocalAgents
)(using system: ActorSystem[?]) {
  private given ExecutionContext = system.executionContext

  /** 予備を、足した順に持ちます。順番は JADE の輪の番号です。 */
  private val replicas = AtomicReference(Vector.empty[Replicas.Replica])

  private val numbers = AtomicInteger()

  private val link = ReplicaLink(transport, local)

  private val briefing =
    ReplicaBriefing(platformName, host, registry, link, () => nodes)

  /** 予備のメインコンテナーの名前に付ける番号です。 */
  def next(): Int =
    numbers.incrementAndGet()

  /** 予備を足します。これまでのコンテナーと、ほかの予備を知らせ終えると完了します。 */
  def add(manager: TransportAddress): Future[Unit] = {
    val address = ManagerAddress.read(manager)
    val added = Replicas.Replica(manager, address, None)
    val others = replicas.getAndUpdate(_ :+ added)
    for {
      // 予備同士が互いを知らないと、止まったときに、どれも引き継いでしまいます
      _ <-
        Future.traverse(others)(other => {
          tellReplica(address, other.manager)
            .flatMap(_ => tellReplica(other.address, manager))
        })
      containers <- registry.read(_.containers.values.toSeq)
      _ <-
        (self +: containers).foldLeft(Future.unit)((previous, node) => {
          previous.flatMap(_ => briefing.joined(address, node))
        })
    } yield ()
  }

  /** 予備のコンテナーが参加しました。 */
  def joined(node: NodeRef): Unit = {
    val port = node.addresses.headOption.map(_.port)
    replicas.updateAndGet(_.map(replica => {
      if (replica.node.isEmpty && port.contains(replica.address.port))
        replica.copy(node = Some(node))
      else replica
    }))
    ()
  }

  def added(node: NodeRef): Unit = {
    // 予備に、自分自身は知らせません。名前の違う同じノードが増えて、輪の番号がずれます
    replicas.get()
      .filterNot(named(_, node.name))
      .foreach(replica => briefing.joined(replica.address, node))
  }

  /** 引き継ぐ前から後ろに居た予備を受け持ちます。止まったメインコンテナーは、輪から外させます。 */
  def inherit(behind: Seq[Replicas.Replica], gone: NodeRef): Unit = {
    replicas.set(behind.toVector)
    val manager =
      gone.addresses.headOption
        .fold("")(ManagerAddress.write)
    behind.foreach(forget(_, TransportAddress(manager), 0, gone.name))
  }

  // 予備に、輪の `index` 番が居なくなったことを知らせます
  private def forget(
      replica: Replicas.Replica,
      manager: TransportAddress,
      index: Int,
      name: ContainerName
  ): Unit = {
    replica.node.foreach(
      link.send(
        _,
        Verb.RemoveReplica,
        Value.Text(manager),
        Value.Number(index)
      )
    )
    link.call(
      replica.address,
      PlatformCommand.RemoveReplica,
      Value.Text(manager),
      Value.Flag(true)
    )
    link.call(
      replica.address,
      PlatformCommand.RemoveNode,
      briefing.description(NodeRef(name, NodeId(0), platformName, Nil)),
      Value.Flag(true)
    )
  }

  def removed(name: ContainerName): Unit = {
    val before = replicas.getAndUpdate(_.filterNot(named(_, name)))
    val index = before.indexWhere(named(_, name))
    before
      .filterNot(named(_, name))
      .foreach(replica => {
        // 輪の番号を詰めさせます。このメインコンテナーが 0 番です
        before
          .lift(index)
          .fold({
            link.call(
              replica.address,
              PlatformCommand.RemoveNode,
              briefing.description(NodeRef(name, NodeId(0), platformName, Nil)),
              Value.Flag(true)
            )
            ()
          })(gone => forget(replica, gone.manager, index + 1, name))
      })
  }

  private def named(replica: Replicas.Replica, name: ContainerName): Boolean =
    replica.node.exists(_.name == name)

  private def nodes: Seq[NodeRef] =
    replicas.get().flatMap(_.node)

  private def tellReplica(
      to: Endpoint,
      manager: TransportAddress
  ): Future[Unit] =
    link.call(
      to,
      PlatformCommand.AddReplica,
      Value.Text(manager),
      Value.Flag(true)
    )

  def born(id: AgentId, container: ContainerName): Unit = {
    broadcast(
      Verb.BornAgent,
      Value.Agent(id),
      Value.Container(ContainerId(container, host))
    )
  }

  def dead(id: AgentId): Unit = {
    broadcast(Verb.DeadAgent, Value.Agent(id))
  }

  def mtp(
      descriptor: MtpDescriptor,
      container: ContainerName,
      added: Boolean
  ): Unit = {
    broadcast(
      if (added) Verb.MtpAdded else Verb.MtpDropped,
      Value.Mtp(descriptor),
      Value.Container(ContainerId(container, host))
    )
  }

  /** 予備からの、MainReplicationService の命令に答えます。 */
  def serve(request: ReplicationRequest): Future[Value] =
    request match {
      // このメインコンテナーは、輪の先頭です
      case ReplicationRequest.GetLabel =>
        Future.successful(Value.Number(0))
      case ReplicationRequest.GetAddress =>
        Future.successful(Value.Text(own))
      case ReplicationRequest.AddReplica(name) =>
        briefing.fill(name).map(_ => Value.Null)
      // 予備の上のエージェントは、予備が知らせてきます
      case ReplicationRequest.Born(id, to) =>
        registry.claim(id.localName, to.name).map(_ => Value.Null)
      case ReplicationRequest.Dead(id) =>
        registry.update(_.forget(id.localName))
        Future.successful(Value.Null)
      // 表と MTP は、こちらから予備に知らせるものです
      case ReplicationRequest.FillTable(_) |
          ReplicationRequest.MtpInstalled(_, _) |
          ReplicationRequest.MtpRemoved(_, _) | ReplicationRequest.Ignored =>
        Future.successful(Value.Null)
    }

  private def own: TransportAddress =
    ManagerAddress.write(transport.address)

  private def broadcast(verb: Verb, params: Value*): Unit = {
    nodes.foreach(link.send(_, verb, params*))
  }
}

private[jicp] object Replicas {

  /** 1 つの予備です。`manager` は `jicp://` で始まるアドレスです。 */
  final case class Replica(
      manager: TransportAddress,
      address: Endpoint,
      node: Option[NodeRef]
  )
}
