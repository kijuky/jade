package io.github.kijuky.jade.zio

import io.github.kijuky.jade.common.model.Performative
import zio.Duration
import zio.Runtime
import zio.Scope
import zio.Unsafe
import zio.ZIO

import java.util.concurrent.TimeoutException

/** ZIO の効果を、テストの中で動かす道具です。 */
private[jade] object ZioTesting {

  /** `effect` を動かし、結果を返します。30 秒で終わらなければ失敗します。`Scope` は、終わると閉じます。 */
  def run[A](effect: ZIO[Scope, Throwable, A]): A =
    Unsafe.unsafely(
      Runtime.default.unsafe
        .run(
          ZIO
            .scoped(effect)
            .timeoutFail(TimeoutException("test timed out"))(
              Duration.fromSeconds(30)
            )
        )
        .getOrThrowFiberFailure()
    )

  /** REQUEST に、`prefix:` を付けた内容の INFORM で答えます。 */
  def echo(prefix: String): ZioAgent =
    ZioAgent(context => {
      Behaviour.cyclic(
        context
          .receive(MessageTemplate.performative(Performative.Request))
          .flatMap(message => {
            context.send(
              message.reply(Performative.Inform, s"$prefix:${message.content}")
            )
          })
      )
    })
}
