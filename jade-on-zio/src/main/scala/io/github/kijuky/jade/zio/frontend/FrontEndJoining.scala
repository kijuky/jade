package io.github.kijuky.jade.zio.frontend

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.FrontEndOptions
import io.github.kijuky.jade.common.Host
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.common.jicp.frontend.device.FrontEndContainer
import io.github.kijuky.jade.common.local.Topics
import io.github.kijuky.jade.common.security.crypto.Keyring
import io.github.kijuky.jade.zio.Assembly
import io.github.kijuky.jade.zio.Residents
import io.github.kijuky.jade.zio.ZioPlatform
import io.github.kijuky.jade.zio.jicp.ContainerAgents
import io.github.kijuky.jade.zio.jicp.ZioEngine
import zio.Clock
import zio.Promise
import zio.Scope
import zio.ZIO

import java.util.concurrent.atomic.AtomicReference

/** 分割コンテナーの FrontEnd になるコンテナーを組み立てます。BackEnd との通信は jade-on-pekko と共有します。 */
private[zio] object FrontEndJoining {

  def join(
      leader: Endpoint,
      options: FrontEndOptions,
      security: Security
  ): ZIO[Scope, Throwable, ZioPlatform] =
    for {
      engine <- ZioEngine.make
      clock <- Clock.javaClock
      residents <- Residents.make
      ready <- Promise.make[Nothing, ZioPlatform]
      topics = Topics()
      keyring = AtomicReference(Option.empty[Keyring])
      agents =
        ContainerAgents(residents, topics, keyring, ready, "", engine, identity)
      container <-
        ZIO.fromFuture(_ => {
          FrontEndContainer
            .connect(leader, security, options, agents)(using engine, clock)
        })
      _ <- ZIO.addFinalizer(ZIO.fromFuture(_ => container.close()).ignore)
      platform <-
        Assembly.assemble(
          container.platformName,
          container.addresses,
          security,
          residents,
          Some(container),
          topics,
          keyring,
          engine,
          Host.Loopback
        )
      _ <- ready.succeed(platform)
    } yield platform
}
