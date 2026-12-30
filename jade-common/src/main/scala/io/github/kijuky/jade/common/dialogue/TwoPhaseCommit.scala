package io.github.kijuky.jade.common.dialogue

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.MessageTemplate
import io.github.kijuky.jade.common.model.Performative

import java.time.Duration
import java.time.Instant

/** 全員がそろってするか、誰もしないかを決めるプロトコルです。FIPA ではなく JADE のもので、2 相コミットです。
  *
  * JADE の `TwoPhInitiator` と `TwoPhResponder` にあたり、互いに通信できます。
  */
object TwoPhaseCommit {
  private val expected =
    Expectation.once({
      case Performative.Cfp     => Set(Performative.Propose)
      case Performative.QueryIf =>
        Set(
          Performative.Confirm,
          Performative.Disconfirm,
          Performative.Inform
        )
      case _ => Set(Performative.Inform)
    })

  /** 結果です。 */
  enum Outcome {

    /** 全員が準備できたので、することを伝えました。`replies` は、その結果です。 */
    case Committed(replies: Replies)

    /** そろわなかったので、準備した相手に、やめることを伝えました。`replies` は、そろわなかったときの返信です。 */
    case Aborted(replies: Replies)
  }

  /** `cfp` を宛先の全員に送り、提案、準備、実行の順に進めます。
    *
    * @param each 1 つの段階で返信を待つ時間です。過ぎた相手は、準備できなかったものとします
    */
  def commit[F[_]](cfp: AclMessage, each: Duration): Dialogue[F, Outcome] =
    phase[F](Seq(cfp), each).flatMap(proposed => {
      val proposals = proposed.of(Performative.Propose)
      if (proposed.all(Performative.Propose))
        phase[F](proposals.map(_.reply(Performative.QueryIf)), each)
          .flatMap(vote(proposals, _, each))
      else abort(proposed, proposals, each)
    })

  private def vote[F[_]](
      proposals: Seq[AclMessage],
      votes: Replies,
      each: Duration
  ): Dialogue[F, Outcome] = {
    val ready = votes.of(Performative.Confirm)
    if (votes.all(Performative.Confirm, Performative.Inform))
      phase[F](ready.map(_.reply(Performative.AcceptProposal)), each)
        .map(Outcome.Committed.apply)
    else {
      // 返信の無い相手も、準備はできているかもしれないので、やめることを伝えます
      val unknown =
        proposals.filter(_.sender.exists(from => {
          votes.silent.exists(_.name.equalsIgnoreCase(from.name))
        }))
      abort(votes, ready ++ unknown, each)
    }
  }

  private def abort[F[_]](
      reason: Replies,
      prepared: Seq[AclMessage],
      each: Duration
  ): Dialogue[F, Outcome] =
    phase[F](prepared.map(_.reply(Performative.RejectProposal)), each)
      .map(_ => Outcome.Aborted(reason))

  private def phase[F[_]](
      messages: Seq[AclMessage],
      each: Duration
  ): Dialogue[F, Replies] =
    Dialogue
      .stamp[F]
      .flatMap((_, now) => {
        Exchange[F](expected, None)
          .run(messages.map(within(_, now.plus(each))), _ => true)
          .map(_.all)
      })

  private def within(message: AclMessage, until: Instant): AclMessage =
    message.copy(replyBy = Some(until))

  /** `template` に合う CFP に応じ続けます。別々の会話には、並行に応じます。 */
  def respond[F[_]](template: MessageTemplate)(
      participant: Participant[F]
  ): Dialogue[F, Nothing] =
    Responding.each(template)(cfp => {
      step(participant, cfp, cfp)
    })

  private def step[F[_]](
      participant: Participant[F],
      cfp: AclMessage,
      asked: AclMessage
  ): Dialogue[F, Unit] =
    Responding
      .answer(asked)(work(participant, asked))
      .flatMap(sent => {
        if (going(sent.performative))
          Dialogue
            .receive[F](Responding.next(cfp, sent) && instructions)
            .flatMap(step(participant, cfp, _))
        else Dialogue.unit
      })

  private def work[F[_]](
      participant: Participant[F],
      asked: AclMessage
  ): F[AclMessage] =
    asked.performative match {
      case Performative.QueryIf        => participant.prepare(asked)
      case Performative.AcceptProposal => participant.commit(asked)
      case Performative.RejectProposal => participant.abort(asked)
      case _                           => participant.propose(asked)
    }

  private val going: Set[Performative] =
    Set(Performative.Propose, Performative.Confirm)

  private val instructions: MessageTemplate =
    MessageTemplate(message => {
      message.performative match {
        case Performative.QueryIf | Performative.AcceptProposal |
            Performative.RejectProposal | Performative.Cfp =>
          true
        case _ => false
      }
    })
}

/** [[TwoPhaseCommit]] で応じる側です。 */
trait Participant[F[_]] {

  /** CFP に、PROPOSE か FAILURE で答えます。 */
  def propose(cfp: AclMessage): F[AclMessage]

  /** 準備して、できれば CONFIRM、できなければ DISCONFIRM で答えます。することが無ければ INFORM です。
    *
    * CONFIRM を返したら、[[commit]] と [[abort]] のどちらもできるようにしておきます。
    */
  def prepare(query: AclMessage): F[AclMessage]

  /** 準備したことを実行して、INFORM で答えます。 */
  def commit(accept: AclMessage): F[AclMessage]

  /** 準備したことを取り消して、INFORM で答えます。 */
  def abort(reject: AclMessage): F[AclMessage]
}
