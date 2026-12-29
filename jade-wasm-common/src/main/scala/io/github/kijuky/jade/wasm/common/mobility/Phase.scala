package io.github.kijuky.jade.wasm.common.mobility

import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.ConversationId
import io.github.kijuky.jade.wasm.common.Guest
import io.github.kijuky.jade.wasm.common.Step
import scodec.bits.ByteVector

/** WASM のエージェントの、移動の段階です。モジュールを動かすのは `Running` のときだけです。 */
private[mobility] enum Phase {
  case Running(guest: Guest)

  /** 受け入れてもらえるかを尋ねています。 */
  case Asking(guest: Guest, trip: Trip)

  /** 状態を渡し、作られるのを待っています。ここまでは、やめて `Running` に戻れます。 */
  case Creating(guest: Guest, trip: Trip)

  /** 本人を移しました。もう動きません。`confirmed` になってから、届いたメッセージを転送します。 */
  case Gone(conversation: ConversationId, to: AgentId, confirmed: Boolean)

  /** 移動先に作られ、本人が移ってくるのを待っています。
    *
    * @param before 戻ってきた場合の、それまでの段階です。取り消されると、ここに戻ります
    */
  case Waiting(arrival: Arrival, before: Option[Gone])
}

/** 出かける移動です。 */
private[mobility] final case class Trip(
    conversation: ConversationId,
    dock: AgentId,
    data: ByteVector
)

/** やって来る移動です。
  *
  * @param from 移動元のエージェントです
  * @param first `resume` の中で頼まれたことです。本人が移ってくるまで行いません
  */
private[wasm] final case class Arrival(
    conversation: ConversationId,
    from: AgentId,
    guest: Guest,
    first: Step
) {
  def isWith(other: ConversationId, sender: AgentId): Boolean =
    conversation == other && from.name.equalsIgnoreCase(sender.name)
}
