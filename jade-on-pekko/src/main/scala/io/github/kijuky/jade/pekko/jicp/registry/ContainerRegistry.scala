// Written with reference to JADE 4.6.0. Notice added on 2026-12-29.
// Copyright (C) 2000 CSELT S.p.A. and Telecom Italia S.p.A. (JADE), 2026 kijuky. LGPL 2.1.

package io.github.kijuky.jade.pekko.jicp.registry

import io.github.kijuky.jade.common.jicp.protocol.NodeRef
import io.github.kijuky.jade.common.model.ContainerName
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.common.model.NodeId
import io.github.kijuky.jade.pekko.assembly.Scope
import org.apache.pekko.actor.typed.ActorRef
import org.apache.pekko.actor.typed.Behavior
import org.apache.pekko.actor.typed.Scheduler
import org.apache.pekko.actor.typed.scaladsl.AskPattern.*
import org.apache.pekko.actor.typed.scaladsl.Behaviors
import org.apache.pekko.util.Timeout

import scala.concurrent.Future
import scala.concurrent.duration.*

/** [[Registry]] を 1 つの actor の状態にして、変更と参照を順番に処理します。 */
private[jicp] final class ContainerRegistry(
    removed: (ContainerName, Seq[LocalName]) => Unit,
    initial: Registry
)(using scope: Scope) {
  private val system = scope.system
  private given Timeout = 10.seconds
  private given Scheduler = system.scheduler

  private val actor =
    scope.spawn(ContainerRegistry.behavior(initial), "containers")

  /** 追加して、付けた名前を返します。 */
  def add(node: NodeRef): Future[ContainerName] =
    modify(_.add(node))

  /** エージェントの居場所を足せたら `true` です。 */
  def claim(agent: LocalName, container: ContainerName): Future[Boolean] =
    modify(registry => {
      registry
        .claim(agent, container)
        .fold((registry, false))(next => (next, true))
    })

  /** エージェントの居場所を変えられたら `true` です。 */
  def move(agent: LocalName, container: ContainerName): Future[Boolean] =
    modify(registry => {
      registry
        .move(agent, container)
        .fold((registry, false))(next => (next, true))
    })

  private def modify[A](change: Registry => (Registry, A)): Future[A] =
    actor.ask[A](ContainerRegistry.Message.Modify(change, _))

  /** コンテナーを外します。外したことと、そこに居たエージェントを `removed` に知らせます。 */
  def remove(name: ContainerName): Unit = {
    removeWhere((found, _) => found == name)
  }

  def removeNode(id: NodeId): Unit = {
    removeWhere((_, node) => node.id == id)
  }

  private def removeWhere(matches: (String, NodeRef) => Boolean): Unit = {
    modify(registry => {
      val names = registry.containers.filter(matches(_, _)).keys.toSeq
      val gone = names.map(name => name -> registry.residents(name))
      (names.foldLeft(registry)(_.remove(_)), gone)
    }).foreach(_.foreach(removed(_, _)))(using system.executionContext)
  }

  def update(change: Registry => Registry): Unit = {
    actor ! ContainerRegistry.Message.Update(change)
  }

  def read[A](value: Registry => A): Future[A] =
    actor.ask[A](ContainerRegistry.Message.Read(value, _))

  /** コンテナーがあれば `action` を呼び、無ければ `false` です。 */
  def withNode(name: ContainerName)(
      action: NodeRef => Future[Boolean]
  ): Future[Boolean] =
    read(_.containers.get(name))
      .flatMap(_.fold(Future.successful(false))(action))(using
        system.executionContext
      )
}

private[jicp] object ContainerRegistry {
  enum Message {
    case Modify[A](change: Registry => (Registry, A), replyTo: ActorRef[A])
        extends ContainerRegistry.Message
    case Update(change: Registry => Registry)
    case Read[A](value: Registry => A, replyTo: ActorRef[A])
        extends ContainerRegistry.Message

    /** この依頼を処理して、次の状態を返します。 */
    def apply(registry: Registry): Registry =
      this match {
        case Modify(change, replyTo) =>
          val (next, answer) = change(registry)
          replyTo ! answer
          next
        case Update(change)       => change(registry)
        case Read(value, replyTo) =>
          replyTo ! value(registry)
          registry
      }
  }

  private def behavior(
      registry: Registry
  ): Behavior[ContainerRegistry.Message] =
    Behaviors.receiveMessage[ContainerRegistry.Message](message => {
      behavior(message.apply(registry))
    })
}
