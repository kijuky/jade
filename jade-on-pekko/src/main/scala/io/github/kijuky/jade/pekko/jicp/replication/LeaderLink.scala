// Written with reference to JADE 4.6.0. Notice added on 2026-12-29.
// Copyright (C) 2000 CSELT S.p.A. and Telecom Italia S.p.A. (JADE), 2026 kijuky. LGPL 2.1.

package io.github.kijuky.jade.pekko.jicp.replication

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.jicp.protocol.Command
import io.github.kijuky.jade.common.jicp.protocol.ManagerAddress
import io.github.kijuky.jade.common.jicp.protocol.PlatformCommand
import io.github.kijuky.jade.common.jicp.protocol.Value
import io.github.kijuky.jade.common.model.NodeId
import io.github.kijuky.jade.common.model.TransportAddress
import io.github.kijuky.jade.pekko.jicp.codec.JicpTransport
import org.apache.pekko.actor.typed.ActorSystem
import org.apache.pekko.pattern

import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.duration.FiniteDuration

/** 見張っているメインコンテナーとのやりとりです。引き継がれると、相手が変わります。 */
private[jicp] final class LeaderLink(
    joinedTo: Endpoint,
    transport: JicpTransport,
    patience: FiniteDuration
)(using system: ActorSystem[?]) {
  private given ExecutionContext = system.executionContext

  private val leader = AtomicReference(joinedTo)

  def endpoint: Endpoint =
    leader.get()

  def moveTo(address: TransportAddress): Unit =
    leader.set(ManagerAddress.read(address))

  /** プラットフォームの命令を送ります。応答が無ければ、待たずに失敗にします。 */
  def platform(code: PlatformCommand, params: Value*): Future[Value] = {
    val to = endpoint
    val silent =
      pattern.after(patience, system.classicSystem.scheduler)(
        Future.failed(TimeoutException(s"$to does not answer"))
      )
    val answered =
      transport
        .call(to, Command(code.code, NodeId.Platform, params))
        .map(reply => {
          if (reply.refused) sys.error(s"$to refused $code")
          else reply.params.headOption.getOrElse(Value.Null)
        })
    Future.firstCompletedOf(Seq(answered, silent))
  }

  def send(command: Command): Future[Command] =
    transport.call(endpoint, command)
}
