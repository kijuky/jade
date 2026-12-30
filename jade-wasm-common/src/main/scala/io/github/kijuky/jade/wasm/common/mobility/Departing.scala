package io.github.kijuky.jade.wasm.common.mobility

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.ConversationId
import io.github.kijuky.jade.wasm.common.Guest

import scala.collection.immutable.Queue

/** 出かける側の手順です。`depart` までは、`stay` で元の場所に戻れます。 */
private[mobility] trait Departing {
  self: Resident =>

  def leave(guest: Guest, dock: AgentId): Reaction =
    guest
      .save()
      .fold(
        failed,
        data => {
          val trip = Trip(host.newConversation(), dock, data)
          val request =
            Handoff.Move(
              id.localName,
              identity,
              code.kind,
              code.needs,
              Guest.Abi,
              code.bytes.length,
              data.length
            )
          Reaction(
            copy(phase = Phase.Asking(guest, trip)),
            Seq(
              Effect.Send(request.to(dock, trip.conversation)),
              Effect.WakeAfter(host.limits.answer)
            )
          )
        }
      )

  def create(guest: Guest, trip: Trip, needed: Boolean): Reaction = {
    val create = Handoff.Create(trip.data, Option.when(needed)(code.bytes))
    Reaction(
      copy(phase = Phase.Creating(guest, trip)),
      Seq(
        Effect.Send(create.to(trip.dock, trip.conversation)),
        Effect.WakeAfter(host.limits.answer)
      )
    )
  }

  // ここを過ぎると、もう動きません
  def depart(guest: Guest, trip: Trip, to: AgentId): Reaction = {
    guest.close()
    host.residents.left(identity, id.localName)
    copy(phase = Phase.Gone(trip.conversation, to, false), alarm = None)
      .transfer(trip.conversation, to)
  }

  def transfer(there: ConversationId, to: AgentId): Reaction =
    Reaction(
      this,
      Seq(
        Effect.Send(Handoff.Transfer.to(to, there)),
        Effect.WakeAfter(host.limits.resend)
      )
    )

  def follow(there: ConversationId, to: AgentId): Reaction =
    Reaction(
      copy(phase = Phase.Gone(there, to, true), held = Queue.empty),
      held.map(forward(_, there, to)) :+
        Effect.WakeAfter(host.limits.forwarding)
    )

  def forward(
      message: AclMessage,
      there: ConversationId,
      to: AgentId
  ): Effect =
    Effect.Send(Handoff.Forwarded(message).to(to, there))

  /** 移動をやめて、ここで続けます。モジュールには、最初に理由を通知します。 */
  def stay(guest: Guest, trip: Trip, reason: Reason): Reaction = {
    val notice =
      Handoff.Failed(reason).to(id, trip.conversation).copy(sender = Some(id))
    val cancel = Handoff.Cancelled.to(trip.dock, trip.conversation)
    // 移動している間は、返事を待つのに使っていたので、モジュールのタイマーを掛け直します
    copy(phase = Phase.Running(guest), held = notice +: held)
      .drain(Effect.Send(cancel) +: remind)
  }
}
