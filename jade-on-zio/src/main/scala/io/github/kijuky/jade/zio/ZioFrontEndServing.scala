package io.github.kijuky.jade.zio

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.common.jicp.frontend.BackEnd
import io.github.kijuky.jade.common.jicp.frontend.FrontCommand
import io.github.kijuky.jade.common.jicp.frontend.FrontEndSessions
import io.github.kijuky.jade.common.jicp.frontend.SplitContainer
import io.github.kijuky.jade.common.security.Login
import io.github.kijuky.jade.zio.frontend.ZioSplitMember
import io.github.kijuky.jade.zio.jicp.Joining
import io.github.kijuky.jade.zio.jicp.ZioEngine
import zio.Exit
import zio.Scope
import zio.Task
import zio.ZEnvironment
import zio.ZIO

import scala.concurrent.Promise

/** [[ZioFrontEnds]] を作るエントリーポイントです。 */
trait ZioFrontEndServing {

  /** 待ち受けを始めて、そのポートを返します。 */
  private[zio] def accept(
      at: Endpoint,
      security: Security,
      sessions: FrontEndSessions
  )(using ZioEngine): ZIO[Scope, Throwable, Port]

  /** `leader` のメインコンテナーに参加する FrontEnd を、`at` で受け付けます。`Scope` を閉じると、受け付けをやめます。 */
  def serve(
      leader: Endpoint,
      at: Endpoint
  ): ZIO[Scope, Throwable, ZioFrontEnds] =
    serving(leader, at, Security.none, None)

  /** `security.containers` があれば、FrontEnd との接続を、その証明書で TLS にします。 */
  def serve(
      leader: Endpoint,
      at: Endpoint,
      security: Security
  ): ZIO[Scope, Throwable, ZioFrontEnds] =
    serving(leader, at, security, None)

  /** JADE-S のメインコンテナーに、`login` のユーザーとして参加させます。FrontEnd のエージェントは、そのユーザーの権限で動きます。 */
  def serve(
      leader: Endpoint,
      at: Endpoint,
      security: Security,
      login: Login
  ): ZIO[Scope, Throwable, ZioFrontEnds] =
    serving(leader, at, security, Some(login))

  private def serving(
      leader: Endpoint,
      at: Endpoint,
      security: Security,
      login: Option[Login]
  ): ZIO[Scope, Throwable, ZioFrontEnds] =
    for {
      joining <-
        ZIO.fromEither(security.joining(login)).mapError(
          IllegalArgumentException(_)
        )
      engine <- ZioEngine.make
      sessions =
        FrontEndSessions(
          at.host,
          (asked, toFrontEnd) => {
            engine.future(
              split(leader, at, asked, toFrontEnd, joining, login, engine)
            )
          }
        )(using engine)
      _ <- ZIO.addFinalizer(ZIO.succeed(sessions.endAll()))
      port <- accept(at, security, sessions)(using engine)
    } yield ZioFrontEnds(port)

  // FrontEnd ごとの Scope で参加して、BackEnd を閉じると、その Scope を閉じます
  private def split(
      leader: Endpoint,
      at: Endpoint,
      asked: Map[String, String],
      toFrontEnd: FrontCommand => Unit,
      security: Security,
      login: Option[Login],
      engine: ZioEngine
  ): Task[BackEnd] = {
    val made = Promise[SplitContainer]()
    val local = Endpoint(at.host, Port.Any)
    Scope.make.flatMap(scope => {
      Joining
        .join(
          leader,
          local,
          local,
          security,
          login,
          SplitContainer.forwardTo(made.future)
        )
        .provideEnvironment(ZEnvironment(scope))
        .flatMap(platform => {
          ZIO.fromFuture(_ => {
            SplitContainer.welcome(
              ZioSplitMember(platform, scope, engine),
              asked,
              toFrontEnd
            )
          })
        })
        .tapBoth(
          _ => scope.close(Exit.unit),
          container => ZIO.succeed(made.success(container))
        )
    })
  }
}
