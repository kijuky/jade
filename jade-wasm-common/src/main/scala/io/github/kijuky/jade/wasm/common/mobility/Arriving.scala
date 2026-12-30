package io.github.kijuky.jade.wasm.common.mobility

import io.github.kijuky.jade.common.model.AgentName

/** やって来る側の手順です。`settle` まで、モジュールは動かしません。 */
private[mobility] trait Arriving {
  self: Resident =>

  def announce(arrival: Arrival): Reaction =
    Reaction(
      this,
      Seq(
        Effect.Send(Handoff.Created.to(arrival.from, arrival.conversation)),
        Effect.WakeAfter(host.limits.resend)
      )
    )

  def settle(arrival: Arrival, before: Seq[Effect]): Reaction = {
    val settled =
      copy(
        phase = Phase.Running(arrival.guest),
        visits =
          visits.updated(
            arrival.conversation,
            AgentName.key(arrival.from.name)
          )
      ).stepped(Right(arrival.first))
    settled.copy(effects = before ++ settled.effects)
  }

  def abandon(
      arrival: Arrival,
      before: Option[Phase.Gone]
  ): Reaction =
    before.fold(Reaction(this, Seq(Effect.Stop)))(gone => {
      arrival.guest.close()
      host.residents.left(identity, id.localName)
      val back = copy(phase = gone)
      if (gone.confirmed) back.follow(gone.conversation, gone.to)
      else back.transfer(gone.conversation, gone.to)
    })

  /** 転送エージェントに、本人が戻ってきます。移り終えるまでに届いたメッセージは、取っておきます。 */
  def welcome(arrival: Arrival, gone: Phase.Gone): Reaction = {
    host.residents.arrived(identity, id.localName)
    copy(phase = Phase.Waiting(arrival, Some(gone))).announce(arrival)
  }
}
