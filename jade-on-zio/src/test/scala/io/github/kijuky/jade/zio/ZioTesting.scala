package io.github.kijuky.jade.zio

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.Performative
import io.github.kijuky.jade.common.security.crypto.Protection
import zio.Duration
import zio.Queue
import zio.Runtime
import zio.Scope
import zio.Unsafe
import zio.ZIO

import java.util.concurrent.TimeoutException

/** ZIO の効果を、テストの中で動かす道具です。 */
private[jade] object ZioTesting {

  /** `effect` を動かし、結果を返します。30 秒で終わらなければ失敗します。`Scope` は、終わると閉じます。 */
  def run[A](effect: ZIO[Scope, Throwable, A]): A =
    run(Duration.fromSeconds(30))(effect)

  /** `within` で終わらなければ失敗します。 */
  def run[A](within: Duration)(effect: ZIO[Scope, Throwable, A]): A =
    Unsafe.unsafely(
      Runtime.default.unsafe
        .run(
          ZIO
            .scoped(effect)
            .timeoutFail(TimeoutException("test timed out"))(within)
        )
        .getOrThrowFiberFailure()
    )

  /** 届いたメッセージを、すべて `got` に入れます。 */
  def recorder(got: Queue[AclMessage]): ZioAgent =
    ZioAgent(context => Behaviour.cyclic(context.receive.flatMap(got.offer)))

  /** 起動したら `messages` を `protection` を付けて送り、届いた返事を `got` に入れます。 */
  def sender(
      messages: Seq[AclMessage],
      protection: Protection,
      got: Queue[AclMessage]
  ): ZioAgent =
    ZioAgent(context => {
      ZIO.foreachDiscard(messages)(context.send(_, protection)) *>
        Behaviour.cyclic(context.receive.flatMap(got.offer))
    })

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
