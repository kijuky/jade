package io.github.kijuky.jade.wasm.common.mobility

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.LocalName

import scala.concurrent.duration.FiniteDuration

/** 実行環境によらないエージェントです。通信も時間待ちもせず、してほしいことを [[Effect]] で返します。
  *
  * JADE、Pekko などの実装は、イベントを順に渡し、返ったことを順に行います。
  */
private[jade] trait Automaton {

  /** エージェントとして起動した直後です。 */
  def begin: Reaction

  def receive(message: AclMessage): Reaction

  /** [[Effect.WakeAfter]] の時間が過ぎました。 */
  def wake: Reaction

  /** エージェントが終わりました。どんな終わり方でも、最後の姿に対して 1 度呼びます。 */
  def close(): Unit
}

/** イベントに対する答えです。 */
private[jade] final case class Reaction(
    next: Automaton,
    effects: Seq[Effect]
)

private[jade] enum Effect {
  case Send(message: AclMessage)

  /** `delay` の後に `wake` を呼びます。前に頼んだものは取り消します。 */
  case WakeAfter(delay: FiniteDuration)

  /** 同じプラットフォームに、`name` のエージェントを起動します。できなければ `refused` を呼び、メッセージが返れば送ります。 */
  case Spawn(
      name: LocalName,
      agent: Automaton,
      refused: () => Option[AclMessage]
  )

  case Log(text: String)

  /** エージェントを終えます。 */
  case Stop
}
