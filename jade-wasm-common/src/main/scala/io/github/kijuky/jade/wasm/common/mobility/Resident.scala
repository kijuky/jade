package io.github.kijuky.jade.wasm.common.mobility

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.AgentName
import io.github.kijuky.jade.common.model.ConversationId
import io.github.kijuky.jade.wasm.common.AgentCode
import io.github.kijuky.jade.wasm.common.Guest
import io.github.kijuky.jade.wasm.common.Step
import io.github.kijuky.jade.wasm.common.WasmHost
import scodec.bits.ByteVector

import java.time.Instant
import scala.annotation.tailrec
import scala.collection.immutable.Queue

/** WASM のエージェントです。移動した後は、元の名前に届いたメッセージの転送エージェントになります。
  *
  * 移動の決まりは、wiki の「WASM エージェントの移動プロトコル」の「移動の会話」のとおりです。
  *
  * @param held モジュールにまだ渡していないメッセージです
  * @param visits 移ってきた会話と、そのときの移動元の名前です
  * @param alarm モジュールのタイマーの時刻です。移動先には運びません
  */
private[wasm] final case class Resident private[mobility] (
    host: WasmHost,
    id: AgentId,
    code: AgentCode,
    identity: Identity,
    phase: Phase,
    held: Queue[AclMessage],
    visits: Map[ConversationId, String],
    starting: Option[ByteVector],
    alarm: Option[Instant]
) extends Automaton
    with Departing
    with Timing
    with Arriving {
  override def begin: Reaction =
    phase match {
      case Phase.Running(guest) =>
        host.residents.arrived(identity, id.localName)
        copy(starting = None)
          .stepped(guest.start(starting.getOrElse(ByteVector.empty)))
      case _ => wake
    }

  override def wake: Reaction =
    phase match {
      case Phase.Asking(guest, trip)    => stay(guest, trip, Reason.Timeout)
      case Phase.Creating(guest, trip)  => stay(guest, trip, Reason.Timeout)
      case Phase.Waiting(arrival, _)    => announce(arrival)
      case Phase.Gone(there, to, false) => transfer(there, to)
      case Phase.Gone(_, _, true)       => Reaction(this, Seq(Effect.Stop))
      case Phase.Running(guest)         => ring(guest)
    }

  override def close(): Unit = {
    host.residents.ended(identity)
    phase match {
      case Phase.Running(guest)      => guest.close()
      case Phase.Asking(guest, _)    => guest.close()
      case Phase.Creating(guest, _)  => guest.close()
      case Phase.Waiting(arrival, _) => arrival.guest.close()
      case _: Phase.Gone             => ()
    }
  }

  override def receive(message: AclMessage): Reaction =
    if (Handoff.isPartOf(message))
      Handoff
        .read(message)
        .fold(
          Reaction(this, Seq(Effect.Log(s"unreadable: ${message.content}")))
        )(
          converse(message, _)
        )
    else accept(message)

  /** モジュールあてのメッセージです。動いていなければ取っておき、移動した後なら転送します。 */
  private def accept(message: AclMessage): Reaction =
    phase match {
      case Phase.Running(guest)        => stepped(guest.receive(message))
      case Phase.Gone(there, to, true) =>
        Reaction(this, Seq(forward(message, there, to)))
      case _ => Reaction(copy(held = held.enqueue(message)), Nil)
    }

  private def converse(message: AclMessage, handoff: Handoff): Reaction = {
    val conversation = message.conversationId
    val sender = message.sender.getOrElse(AgentId(""))
    def answer(reply: Handoff): Reaction =
      Reaction(this, Seq(Effect.Send(reply.to(sender, conversation))))
    (handoff, phase) match {
      case (Handoff.Forwarded(inner), _)
          if visits.get(conversation).contains(AgentName.key(sender.name)) =>
        accept(inner)
      case (Handoff.Transfer, _) if visits.contains(conversation) =>
        answer(Handoff.Transferred)
      case (Handoff.Transfer, Phase.Waiting(arrival, _))
          if arrival.isWith(conversation, sender) =>
        settle(arrival, answer(Handoff.Transferred).effects)
      case (Handoff.Cancelled, Phase.Waiting(arrival, before))
          if arrival.isWith(conversation, sender) =>
        abandon(arrival, before)
      case (Handoff.Agreed(needed), Phase.Asking(guest, trip))
          if trip.conversation == conversation =>
        create(guest, trip, needed)
      case (Handoff.Created, Phase.Creating(guest, trip))
          if trip.conversation == conversation =>
        depart(guest, trip, sender)
      case (Handoff.Created, Phase.Gone(`conversation`, to, _)) =>
        answer(Handoff.Transfer)
      case (Handoff.Created, _) => answer(Handoff.Cancelled)
      case (Handoff.Transferred, Phase.Gone(`conversation`, to, false)) =>
        follow(conversation, to)
      case (Handoff.Returned, gone: Phase.Gone) =>
        host.residents
          .take(conversation)
          .fold(Reaction(this, Nil))(welcome(_, gone))
      case _ => refused(handoff, conversation)
    }
  }

  // 拒否されたことや、届かなかったことの通知です。本人を移した後のものは、送り直すので、気にしません
  private def refused(
      handoff: Handoff,
      conversation: ConversationId
  ): Reaction = {
    val reason =
      Some(handoff).collect {
        case Handoff.Refused(reason) => reason
        case Handoff.Failed(reason)  => reason
      }
    (reason, phase) match {
      case (Some(why), Phase.Asking(guest, trip))
          if trip.conversation == conversation =>
        stay(guest, trip, why)
      case (Some(why), Phase.Creating(guest, trip))
          if trip.conversation == conversation =>
        stay(guest, trip, why)
      case _ => Reaction(this, Nil)
    }
  }

  // モジュールを動かした結果

  private[mobility] def stepped(result: Either[String, Step]): Reaction =
    result.fold(failed, step => after(step, Nil))

  private[mobility] def failed(problem: String): Reaction =
    Reaction(this, Seq(Effect.Log(problem), Effect.Stop))

  @tailrec
  private def after(step: Step, before: Seq[Effect]): Reaction = {
    val now = arranged(step)
    val effects =
      before ++ step.logged.map(Effect.Log.apply) ++
        step.sent.map(Effect.Send.apply) ++
        step.alarm.toSeq.flatMap(_ => now.remind)
    (phase, step.destination) match {
      case _ if step.quits => Reaction(now, effects :+ Effect.Stop)
      case (Phase.Running(guest), Some(dock)) =>
        val left = now.leave(guest, dock)
        left.copy(effects = effects ++ left.effects)
      case (Phase.Running(guest), None) if held.nonEmpty =>
        val (message, rest) = held.dequeue
        guest.receive(message) match {
          case Right(next)   => now.copy(held = rest).after(next, effects)
          case Left(problem) =>
            Reaction(now, effects :+ Effect.Log(problem) :+ Effect.Stop)
        }
      case _ => Reaction(now, effects)
    }
  }

  private[mobility] def drain(before: Seq[Effect]): Reaction =
    after(Step.empty, before)
}

private[wasm] object Resident {

  def fresh(
      host: WasmHost,
      id: AgentId,
      code: AgentCode,
      guest: Guest,
      arguments: ByteVector
  ): Resident =
    new Resident(
      host,
      id,
      code,
      host.newIdentity(),
      Phase.Running(guest),
      Queue.empty,
      Map.empty,
      Some(arguments),
      None
    )

  /** 移ってくるのを待つエージェントです。 */
  def waiting(
      host: WasmHost,
      id: AgentId,
      code: AgentCode,
      identity: Identity,
      arrival: Arrival
  ): Resident =
    new Resident(
      host,
      id,
      code,
      identity,
      Phase.Waiting(arrival, None),
      Queue.empty,
      Map.empty,
      None,
      None
    )
}
