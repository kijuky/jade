package io.github.kijuky.jade.zio

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.common.jicp.frontend.FrontEndSessions
import io.github.kijuky.jade.common.jicp.frontend.http.HttpFrontEndServer
import io.github.kijuky.jade.zio.jicp.ZioEngine
import zio.Scope
import zio.ZIO

/** [[ZioFrontEnds]] と同じものを、HTTP で待ち受けます。JADE の `jade.imtp.leap.http.HTTPFEDispatcher` が相手です。
  *
  * ほかのマシンから接続できるアドレスで待ち受けるには、`security.containers` が要ります。HTTPS になります。
  */
object ZioHttpFrontEnds extends ZioFrontEndServing {

  private[zio] override def accept(
      at: Endpoint,
      security: Security,
      sessions: FrontEndSessions
  )(using engine: ZioEngine): ZIO[Scope, Throwable, Port] =
    ZIO
      .fromAutoCloseable(
        ZIO.attemptBlocking(HttpFrontEndServer.open(at, security, sessions))
      )
      .map(_.port)
}
