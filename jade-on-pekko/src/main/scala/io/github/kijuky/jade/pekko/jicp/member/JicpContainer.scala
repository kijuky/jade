// Written with reference to JADE 4.6.0. Notice added on 2026-12-29.
// Copyright (C) 2000 CSELT S.p.A. and Telecom Italia S.p.A. (JADE), 2026 kijuky. LGPL 2.1.

package io.github.kijuky.jade.pekko.jicp.member

import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.jicp.protocol.NodeRef
import io.github.kijuky.jade.common.jicp.protocol.Value
import io.github.kijuky.jade.common.jicp.protocol.Verb
import io.github.kijuky.jade.common.model.Topic
import io.github.kijuky.jade.pekko.assembly.Scope
import io.github.kijuky.jade.pekko.delivery.Outboxes
import io.github.kijuky.jade.pekko.jicp.codec.JicpTransport
import io.github.kijuky.jade.pekko.jicp.registry.Services
import io.github.kijuky.jade.pekko.local.IntraPlatform
import io.github.kijuky.jade.pekko.local.Registration
import org.apache.pekko.actor.typed.ActorSystem

import scala.concurrent.ExecutionContext
import scala.concurrent.Future

/** JICP で、ほかのコンテナーと通信するコンテナーの共通部分です。 */
private[jicp] abstract class JicpContainer(
    protected val transport: JicpTransport,
    protected val node: LocalNode
)(using scope: Scope)
    extends IntraPlatform {
  private given system: ActorSystem[?] = scope.system
  protected given ExecutionContext = system.executionContext

  protected val outboxes: Outboxes = Outboxes(system)

  override def port: Port =
    transport.address.port

  /** 1 つのコンテナーに、トピックの登録か解除を知らせます。 */
  protected def tellTopic(
      target: NodeRef,
      registration: Registration,
      registered: Boolean
  ): Future[Unit] = {
    val command =
      Services.horizontal(
        target.id,
        if (registered) Verb.Register else Verb.Deregister,
        Value.Agent(registration.agent),
        Value.Agent(Topic(registration.topic))
      )
    transport
      .callAll(target, command)
      .map(_ => ())
  }
}
