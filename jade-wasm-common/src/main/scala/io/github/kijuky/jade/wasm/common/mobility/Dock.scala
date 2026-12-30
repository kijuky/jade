package io.github.kijuky.jade.wasm.common.mobility

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.AgentName
import io.github.kijuky.jade.common.model.ConversationId
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.common.model.Performative
import io.github.kijuky.jade.wasm.common.AgentCode
import io.github.kijuky.jade.wasm.common.Guest
import io.github.kijuky.jade.wasm.common.Permission
import io.github.kijuky.jade.wasm.common.WasmHost
import scodec.bits.ByteVector

import java.time.Duration
import java.time.Instant

/** 受け入れエージェントです。許したエージェントを作り、後の会話は、作ったエージェントに任せます。
  *
  * @param agreements 受け入れると答えて、状態が届くのを待っている会話です
  */
private[wasm] final case class Dock(
    host: WasmHost,
    id: AgentId,
    agentId: LocalName => AgentId,
    agreements: Map[ConversationId, Dock.Agreement]
) extends Automaton {
  override def begin: Reaction = Reaction(this, Nil)

  override def wake: Reaction = Reaction(this, Nil)

  override def close(): Unit = {}

  override def receive(message: AclMessage): Reaction = {
    val conversation = message.conversationId
    val sender = message.sender.getOrElse(AgentId(""))
    def reply(next: Dock, answer: Handoff): Reaction =
      Reaction(next, Seq(Effect.Send(answer.to(sender, conversation))))
    val handoff =
      Option.when(Handoff.isPartOf(message))(message).flatMap(Handoff.read)
    handoff match {
      case Some(move: Handoff.Move) =>
        objection(sender, move).fold({
          val agreement =
            Dock.Agreement(AgentName.key(sender.name), move, host.clock.instant)
          val waiting = pending.updated(conversation, agreement)
          reply(
            copy(agreements = waiting),
            Handoff.Agreed(host.bytesOf(move.kind.hash).isEmpty)
          )
        })(reason => reply(this, Handoff.Refused(reason)))
      case Some(create: Handoff.Create) =>
        val next = copy(agreements = pending.removed(conversation))
        pending
          .get(conversation)
          .filter(_.sender == AgentName.key(sender.name))
          .toRight(Reason.UnknownConversation)
          .flatMap(agreement => {
            next.build(conversation, sender, agreement.move, create)
          })
          .fold(
            reason => reply(next, Handoff.Failed(reason)),
            effect => Reaction(next, Seq(effect))
          )
      case Some(Handoff.Cancelled) =>
        Reaction(copy(agreements = pending.removed(conversation)), Nil)
      // 転送エージェントが、もう終わっていました
      case Some(_: Handoff.Failed) =>
        host.residents.take(conversation).foreach(_.guest.close())
        Reaction(this, Nil)
      case None if message.performative == Performative.Request =>
        reply(this, Handoff.Refused(Reason.Unsupported))
      case _ => Reaction(this, Nil)
    }
  }

  // 状態が届かないまま時間が過ぎた会話は忘れます。移動元は、もう元の場所で続けています
  private def pending: Map[ConversationId, Dock.Agreement] = {
    val limit = Duration.ofMillis(host.limits.answer.toMillis)
    val now = host.clock.instant
    agreements.filter((_, agreement) => agreement.at.plus(limit).isAfter(now))
  }

  /** 受け入れない理由です。 */
  private def objection(sender: AgentId, move: Handoff.Move): Option[Reason] = {
    val limits = host.limits
    val known = host.residents.find(move.identity)
    val total = host.residents.count + pending.size
    Seq(
      Reason.NotAllowed -> offered(sender, move).isEmpty,
      Reason.NotPermitted -> !move.needs.forall(need => {
        !need.required || granted(sender, move).contains(need.permission)
      }),
      Reason.Unsupported -> (move.abi != Guest.Abi),
      Reason.TooLarge ->
        (move.codeSize > limits.codeSize || move.dataSize > limits.dataSize),
      Reason.AlreadyPresent -> known.exists(!_.away),
      Reason.Busy -> (total >= limits.residents)
    ).collectFirst { case (reason, true) => reason }
  }

  private def offered(
      sender: AgentId,
      move: Handoff.Move
  ): Option[Seq[Permission]] =
    host.admission.permissions(sender, move.kind.hash)

  /** 宣言されたもののうち、使わせるものです。宣言に無いものは、許していても渡しません。 */
  private def granted(
      sender: AgentId,
      move: Handoff.Move
  ): Seq[Permission] = {
    val mine = offered(sender, move).getOrElse(Nil)
    move.needs
      .map(_.permission)
      .filter(wanted => mine.exists(_.covers(wanted)))
  }

  private def build(
      conversation: ConversationId,
      sender: AgentId,
      move: Handoff.Move,
      create: Handoff.Create
  ): Either[Reason, Effect] = {
    val known = host.residents.find(move.identity)
    val own = agentId(known.fold(move.name)(_.name))
    for {
      _ <- Either.cond(!known.exists(!_.away), (), Reason.AlreadyPresent)
      code <- received(move, create.code)
      _ <-
        Either.cond(
          create.data.length <= host.limits.dataSize,
          (),
          Reason.TooLarge
        )
      guest <-
        host
          .load(code, own, granted(sender, move))
          .left
          .map(_ => Reason.BadCode)
      first <-
        guest
          .resume(create.data)
          .left
          .map(_ => {
            guest.close()
            Reason.BadData
          })
    } yield {
      host.keep(code)
      val arrival = Arrival(conversation, sender, guest, first)
      known.fold(spawn(move, code, own, arrival))(_ => {
        // 元の名前の転送エージェントが残っているので、その名前に戻します
        host.residents.offer(arrival)
        Effect.Send(Handoff.Returned.to(own, conversation))
      })
    }
  }

  /** 送られてきたか、前から持っているモジュールです。 */
  private def received(
      move: Handoff.Move,
      sent: Option[ByteVector]
  ): Either[Reason, AgentCode] =
    sent
      .orElse(host.bytesOf(move.kind.hash))
      .map(AgentCode(move.kind.name, move.kind.version, _, move.needs))
      .filter(code => {
        code.kind.hash == move.kind.hash &&
        code.bytes.length <= host.limits.codeSize
      })
      .toRight(Reason.BadCode)

  private def spawn(
      move: Handoff.Move,
      code: AgentCode,
      own: AgentId,
      arrival: Arrival
  ): Effect = {
    // 起動し終える前に、同じエージェントをもう 1 つ作らないように、先にレジストリに載せます
    host.residents.arrived(move.identity, own.localName)
    val resident = Resident.waiting(host, own, code, move.identity, arrival)
    Effect.Spawn(
      own.localName,
      resident,
      () => {
        resident.close()
        Handoff
          .Failed(Reason.AlreadyPresent)
          .to(arrival.from, arrival.conversation)
      }
    )
  }
}

private[wasm] object Dock {

  /** @param sender 移動元の名前の鍵です */
  final case class Agreement(
      sender: String,
      move: Handoff.Move,
      at: Instant
  )
}
