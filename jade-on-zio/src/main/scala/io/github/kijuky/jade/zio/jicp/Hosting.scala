package io.github.kijuky.jade.zio.jicp

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.common.jicp.main.MainContainer
import io.github.kijuky.jade.common.model.PlatformName
import io.github.kijuky.jade.common.security.Guard
import io.github.kijuky.jade.zio.Assembly
import io.github.kijuky.jade.zio.ZioPlatform
import zio.Scope
import zio.ZIO

/** JADE のコンテナーが参加できる、メインコンテナーを組み立てます。メインコンテナーの手続きは jade-on-pekko と共有します。 */
private[zio] object Hosting {

  def main(
      name: PlatformName,
      containers: Endpoint,
      http: Endpoint,
      security: Security,
      guard: Option[Guard]
  ): ZIO[Scope, Throwable, ZioPlatform] =
    for {
      _ <-
        ZIO.foreachDiscard(guard)(found => {
          ZIO.attemptBlocking(found.start(security))
        })
      wiring <- Wiring.make(containers, http, security)
      main <-
        ZIO.fromFuture(_ => {
          MainContainer.start(
            name,
            containers.host,
            wiring.bind,
            wiring.agents(identity),
            None,
            guard
          )(using wiring.engine)
        })
      _ <- ZIO.addFinalizer(ZIO.fromFuture(_ => main.close()).ignore)
      platform <- wiring.assemble(name, main)
      _ <- Assembly.services(platform, containers.host, guard, wiring.engine)
    } yield platform
}
