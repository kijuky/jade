package io.github.kijuky.jade.zio.jicp

import io.github.kijuky.jade.common.runtime.Engine
import zio.Duration
import zio.Executor
import zio.Runtime
import zio.Task
import zio.UIO
import zio.Unsafe
import zio.ZIO

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.duration.FiniteDuration

/** ZIO の上で、jade-common の `Future` で書いた処理を動かします。 */
private[zio] final class ZioEngine(runtime: Runtime[Any], executor: Executor)
    extends Engine {

  val executionContext: ExecutionContext =
    executor.asExecutionContext

  def after[A](delay: FiniteDuration)(task: => Future[A]): Future[A] =
    future(ZIO.fromFuture(_ => task).delay(Duration.fromScala(delay)))

  def warn(message: String): Unit = {
    future(ZIO.logWarning(message))
    ()
  }

  /** `effect` を始め、終わると完了する `Future` を返します。 */
  def future[A](effect: Task[A]): Future[A] =
    Unsafe.unsafely(runtime.unsafe.runToFuture(effect))

  /** `effect` を、終わるまで待って動かします。短い処理だけに使います。 */
  def now[A](effect: Task[A]): A =
    Unsafe.unsafely(runtime.unsafe.run(effect).getOrThrowFiberFailure())
}

private[zio] object ZioEngine {

  /** 今のファイバーの実行環境で作ります。 */
  def make: UIO[ZioEngine] =
    ZIO.runtime[Any].zipWith(ZIO.executor)(ZioEngine(_, _))
}
