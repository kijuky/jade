package io.github.kijuky.jade.wasm.common.runtime

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import scala.concurrent.blocking
import scala.concurrent.duration.FiniteDuration
import scala.util.Try
import scala.util.control.NonFatal

/** モジュールの呼び出しを、時間の上限を付けて動かします。 */
private[wasm] object Bounded {

  /** 過ぎた後、止まるのを待つ長さです。 */
  private val Grace = 1000L

  /** `body` を専用のスレッドで動かし、`within` を過ぎると割り込みます。
    *
    * 深い再帰で使い切るのも、そのスレッドのスタックだけです。
    */
  def run[A](within: FiniteDuration)(body: => A): Either[String, A] = {
    val result = CompletableFuture[Either[String, A]]()
    val thread =
      Thread.ofPlatform.daemon
        .name("wasm-agent")
        .start(() => result.complete(attempt(body)))
    val waited =
      Try(blocking(result.get(within.toMillis, TimeUnit.MILLISECONDS)))
    waited.getOrElse({
      thread.interrupt()
      thread.join(Grace)
      Left(s"did not finish within $within")
    })
  }

  private def attempt[A](body: => A): Either[String, A] =
    try Right(body)
    catch {
      case NonFatal(problem)     => Left(problem.toString)
      case _: StackOverflowError => Left("the call stack is exhausted")
    }
}
