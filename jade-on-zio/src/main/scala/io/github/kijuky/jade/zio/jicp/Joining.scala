package io.github.kijuky.jade.zio.jicp

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.common.jicp.member.MemberJoining
import io.github.kijuky.jade.common.local.AgentControl
import io.github.kijuky.jade.common.security.Login
import io.github.kijuky.jade.common.security.crypto.Keyring
import io.github.kijuky.jade.zio.Assembly
import io.github.kijuky.jade.zio.Residents
import io.github.kijuky.jade.zio.ZioPlatform
import io.github.kijuky.jade.zio.delivery.Router
import zio.Promise
import zio.Scope
import zio.ZIO

import java.util.concurrent.atomic.AtomicReference

/** JADE のメインコンテナーに参加するコンテナーを組み立てます。参加の手続きは jade-on-pekko と共有します。 */
private[zio] object Joining {

  def join(
      leader: Endpoint,
      local: Endpoint,
      http: Endpoint,
      security: Security,
      login: Option[Login],
      adjust: AgentControl => AgentControl
  ): ZIO[Scope, Throwable, ZioPlatform] =
    for {
      engine <- ZioEngine.make
      residents <- Residents.make
      keyring = AtomicReference(Option.empty[Keyring])
      routed <- Promise.make[Nothing, Router]
      ready <- Promise.make[Nothing, ZioPlatform]
      address <- Assembly.http(http, security, routed)
      opened <- JicpSockets.open(local, security, engine)
      agents =
        ContainerAgents(residents, keyring, ready, address, engine, adjust)
      member <-
        ZIO.fromFuture(_ => {
          MemberJoining.join(
            leader,
            opened.head.address,
            agents,
            login,
            opened.last
          )(using engine)
        })
      _ <- ZIO.addFinalizer(ZIO.fromFuture(_ => member.close()).ignore)
      platform <-
        Assembly.assemble(
          member.platformName,
          Seq(address),
          security,
          residents,
          Some(member),
          keyring,
          engine
        )
      _ <- routed.succeed(platform.router)
      _ <- ready.succeed(platform)
    } yield platform
}
