// Written with reference to JADE 4.6.0. Notice added on 2026-12-29.
// Copyright (C) 2000 CSELT S.p.A. and Telecom Italia S.p.A. (JADE), 2026 kijuky. LGPL 2.1.

package io.github.kijuky.jade.pekko.jicp.member

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.common.jicp.protocol.Command
import io.github.kijuky.jade.common.jicp.protocol.ContainerId
import io.github.kijuky.jade.common.jicp.protocol.NodeCommand
import io.github.kijuky.jade.common.jicp.protocol.NodeRef
import io.github.kijuky.jade.common.jicp.protocol.PlatformCommand
import io.github.kijuky.jade.common.jicp.protocol.Value
import io.github.kijuky.jade.common.model.ContainerName
import io.github.kijuky.jade.common.model.PlatformName
import io.github.kijuky.jade.common.model.TransportAddress
import io.github.kijuky.jade.common.security.Login
import io.github.kijuky.jade.pekko.assembly.Scope
import io.github.kijuky.jade.pekko.jicp.codec.JicpTransport
import io.github.kijuky.jade.pekko.jicp.registry.Services
import io.github.kijuky.jade.pekko.local.LocalAgents
import org.apache.pekko.actor.typed.ActorSystem

import scala.PartialFunction
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.Promise

/** 元のメインコンテナーは使えないという知らせです。使えないアドレスと、知らせたメインコンテナーのアドレスです。 */
private[jicp] object ManagerDead {

  def unapply(command: Command): Option[(String, String)] =
    PartialFunction.condOpt((NodeCommand.of(command.code), command.params)) {
      case (
            Some(NodeCommand.PlatformManagerDead),
            Seq(Value.Text(dead), Value.Text(notifying), _*)
          ) =>
        (dead, notifying)
    }
}

/** メインコンテナーに参加する手続きです。 */
private[pekko] object MemberJoining {

  def join(
      main: Endpoint,
      at: Endpoint,
      security: Security,
      local: LocalAgents,
      login: Option[Login]
  )(using scope: Scope): Future[MemberContainer] = {
    given system: ActorSystem[?] = scope.system
    given ExecutionContext = system.executionContext
    val node = LocalNode()
    // 命令への対応には、できあがったコンテナーを使います
    val ready = Promise[MemberContainer]()
    for {
      transport <-
        JicpTransport.bind(at, security, local.warn)(
          handler(node, local, login, ready.future)
        )
      call = MainLink.platformCall(transport, main)
      platformName <-
        call(PlatformCommand.GetPlatformName, Nil).map {
          case Value.Text(name) => name
          case other => sys.error(s"unexpected platform name: $other")
        }
      self =
        NodeRef(
          NodeRef.Unnamed,
          node.id,
          PlatformName(platformName),
          Seq(transport.address)
        )
      description =
        Value.NodeDescription(
          self,
          ContainerId(NodeRef.Unnamed, at.host),
          login.map(_.credentials)
        )
      added <-
        call(
          PlatformCommand.AddNode,
          Seq(description, Services.descriptions, Value.Flag(false))
        )
    } yield {
      val container =
        added match {
          case Value.Text(name) => ContainerId(ContainerName(name), at.host)
          case other            => sys.error(s"cannot join: $other")
        }
      val joined =
        MemberContainer(
          PlatformName(platformName),
          self,
          container,
          MainLink(transport, main),
          transport,
          node,
          local,
          login
        )
      ready.success(joined)
      joined
    }
  }

  private def handler(
      node: LocalNode,
      local: LocalAgents,
      login: Option[Login],
      joined: Future[MemberContainer]
  )(using ExecutionContext): Command => Future[Command] = {
    val commands =
      MemberCommands(
        login.map(_.policy),
        local,
        (name, id) => joined.flatMap(_.report(name, id))
      )
    command => {
      node
        .ping(command)
        .getOrElse(command match {
          case ManagerDead(dead, notifying) =>
            // 参加し直しはメインコンテナーへの依頼なので、応答を先に返します
            joined
              .flatMap(
                _.managerDead(
                  TransportAddress(dead),
                  TransportAddress(notifying)
                )
              )
              .failed
              .foreach(error => local.warn(s"cannot join again: $error"))
            Future.successful(Command.ok(Value.Null))
          case _ => commands.accept(command).map(Command.ok)
        })
    }
  }
}
