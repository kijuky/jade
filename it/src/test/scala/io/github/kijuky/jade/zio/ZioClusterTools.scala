package io.github.kijuky.jade.zio

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.pekko.interop.JadeOutput
import zio.Duration
import zio.Exit
import zio.Schedule
import zio.Scope
import zio.UIO
import zio.ZEnvironment
import zio.ZIO

import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.duration.*

/** メインコンテナーを止めるテストで使うユーティリティです。 */
private[zio] trait ZioClusterTools extends JadeOutput {
  override val munitTimeout: FiniteDuration = 150.seconds

  protected val any: Endpoint = Endpoint.loopback(Port.Any)

  private val askers = AtomicInteger()

  /** `start` で起動したものと、それだけを先に止める処理です。 */
  protected def stoppable[A](
      start: ZIO[Scope, Throwable, A]
  ): ZIO[Scope, Throwable, (A, UIO[Unit])] =
    for {
      own <- ZIO.acquireRelease(Scope.make)(_.close(Exit.unit))
      started <- start.provideEnvironment(ZEnvironment(own))
    } yield (started, own.close(Exit.unit))

  /** `platform` に新しいエージェントを起動し、`to` に尋ねて、`answer` が返るまで繰り返します。
    *
    * エージェントの起動はメインコンテナーに登録するので、メインコンテナーが止まっている間は失敗します。
    */
  protected def greet(
      platform: ZioPlatform,
      to: String,
      answer: String
  ): ZIO[Any, Throwable, Unit] =
    ZIO
      .succeed(s"asker-${askers.incrementAndGet()}")
      .flatMap(ZioTesting.asks(platform, _, AgentId(s"$to@${platform.name}")))
      .filterOrFail(_.contains(answer))(TimeoutException(s"no $answer"))
      .timeoutFail(TimeoutException(s"no $answer"))(Duration.fromSeconds(5))
      .retry(Schedule.spaced(Duration.fromSeconds(1)) && Schedule.recurs(40))
      .unit
}
