// Written with reference to JADE 4.6.0. Notice added on 2026-12-29.
// Copyright (C) 2000 CSELT S.p.A. and Telecom Italia S.p.A. (JADE), 2026 kijuky. LGPL 2.1.

package io.github.kijuky.jade.pekko.jicp.frontend

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.common.jicp.frontend.FrontEndReplies
import io.github.kijuky.jade.common.jicp.frontend.FrontEndSessions
import io.github.kijuky.jade.common.jicp.frontend.http.HttpFrontEndServer
import io.github.kijuky.jade.pekko.Listening
import io.github.kijuky.jade.pekko.assembly.Scope
import org.apache.pekko.actor.typed.ActorSystem
import org.apache.pekko.stream.Materializer
import org.apache.pekko.stream.scaladsl.Sink

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.util.Try

/** JADE の分割コンテナーの FrontEnd（`jade.MicroBoot` など）の接続を受け付けます。 */
private[pekko] final class FrontEndServer private (
    val port: Port,
    stop: () => Unit
) extends AutoCloseable {
  override def close(): Unit = stop()
}

private[pekko] object FrontEndServer {

  /** 待ち受けの始め方です。 */
  type Bind =
    (Endpoint, Security, FrontEndSessions, Scope) => Future[FrontEndServer]

  /** JICP で待ち受けます。 */
  def jicp(
      at: Endpoint,
      security: Security,
      sessions: FrontEndSessions,
      scope: Scope
  ): Future[FrontEndServer] = {
    given system: ActorSystem[?] = scope.system
    given ExecutionContext = system.executionContext
    given Materializer = scope.materializer
    val flows =
      FrontEndFlows(FrontEndReplies(at.host, sessions)(using scope.engine))
    Listening
      .on(security, at)(using system)
      .to(Sink.foreach(incoming => {
        incoming.handleWith(flows.flow)
        ()
      }))
      .run()
      .map(binding => {
        FrontEndServer(
          Port(binding.localAddress.getPort),
          () => {
            sessions.endAll()
            binding.unbind()
            ()
          }
        )
      })
  }

  /** HTTP で待ち受けます。 */
  def http(
      at: Endpoint,
      security: Security,
      sessions: FrontEndSessions,
      scope: Scope
  ): Future[FrontEndServer] =
    Future.fromTry(Try({
      val server =
        HttpFrontEndServer.open(at, security, sessions)(using scope.engine)
      FrontEndServer(server.port, () => server.close())
    }))
}
