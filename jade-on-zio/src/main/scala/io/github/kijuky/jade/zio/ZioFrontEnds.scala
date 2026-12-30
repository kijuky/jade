package io.github.kijuky.jade.zio

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.common.jicp.frontend.FrontEndReplies
import io.github.kijuky.jade.common.jicp.frontend.FrontEndSessions
import io.github.kijuky.jade.zio.frontend.FrontEndSockets
import io.github.kijuky.jade.zio.jicp.Listener
import io.github.kijuky.jade.zio.jicp.ZioEngine
import zio.Exit
import zio.Scope
import zio.ZEnvironment
import zio.ZIO

/** JADE の分割コンテナー（`jade.MicroBoot` など）の FrontEnd を受け付けるエンドポイントです。[[ZioFrontEnds.serve]] か
  * [[ZioHttpFrontEnds.serve]] で作ります。
  *
  * FrontEnd の `-host` と `-port` には、このエンドポイントを指定します。つないできた FrontEnd それぞれに、その代わりをする ZIO のコンテナーを
  * 1 つ作り、メインコンテナーに参加させます。切れた接続は、FrontEnd の指定する時間まで再接続を待ち、来なければコンテナーを閉じます。
  */
final class ZioFrontEnds private[zio] (val port: Port)

object ZioFrontEnds extends ZioFrontEndServing {

  private[zio] override def accept(
      at: Endpoint,
      security: Security,
      sessions: FrontEndSessions
  )(using engine: ZioEngine): ZIO[Scope, Throwable, Port] =
    for {
      listener <- Listener.open(at, security)
      sockets = FrontEndSockets(FrontEndReplies(at.host, sessions))
      connections <- ZIO.acquireRelease(Scope.make)(_.close(Exit.unit))
      _ <-
        sockets
          .accept(listener)
          .provideEnvironment(ZEnvironment(connections))
          .forkScoped
    } yield listener.port
}
