package io.github.kijuky.jade.common.dialogue

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.MessageTemplate
import io.github.kijuky.jade.common.model.Performative

/** 仕事を募って、提案を選ぶプロトコル（fipa-contract-net、fipa-iterated-contract-net）です。
  *
  * JADE の `ContractNetInitiator`、`ContractNetResponder`、`SSIteratedContractNetResponder` にあたり、
  * 互いに通信できます。
  */
object ContractNet {
  private val expected =
    Expectation.once({
      case Performative.Cfp => Set(Performative.Propose, Performative.Refuse)
      case Performative.AcceptProposal => Set(Performative.Inform)
    })

  private def expectsReply(sent: Performative): Boolean =
    sent == Performative.Cfp || sent == Performative.AcceptProposal

  /** `cfp` を宛先の全員に送り、`cfp.replyBy` まで提案を集めて、`choose` で選びます。
    *
    * `choose` は、提案への返信を返します。ACCEPT_PROPOSAL を返すと、その相手の結果を待ちます。
    * CFP を返すと、もう一度提案を募ります。返信を決めなかった提案は、REJECT_PROPOSAL で断ります。
    *
    * @return 受け入れた提案の結果です
    */
  def call[F[_]](
      cfp: AclMessage
  )(choose: Replies => F[Seq[AclMessage]]): Dialogue[F, Replies] =
    round(Seq(cfp), choose, Replies(Nil, Nil))

  private def round[F[_]](
      messages: Seq[AclMessage],
      choose: Replies => F[Seq[AclMessage]],
      results: Replies
  ): Dialogue[F, Replies] = {
    val hiring = messages.exists(_.performative == Performative.Cfp)
    Exchange[F](expected, None)
      .run(messages, expectsReply)
      .flatMap(got => {
        val offers = got.to(_.performative == Performative.Cfp)
        val done = got.to(_.performative != Performative.Cfp)
        val all =
          Replies(
            results.replies ++ done.replies,
            results.silent ++ done.silent
          )
        if (hiring)
          Dialogue
            .perform(choose(offers))
            .flatMap(decided => {
              round(decided ++ rejections(offers, decided), choose, all)
            })
        else Dialogue.done(all)
      })
  }

  private def rejections(
      offers: Replies,
      decided: Seq[AclMessage]
  ): Seq[AclMessage] = {
    val answered = decided.flatMap(_.receivers).map(_.name).toSet
    offers
      .of(Performative.Propose)
      .filterNot(_.sender.exists(from => answered(from.name)))
      .map(_.reply(Performative.RejectProposal))
  }

  /** `template` に合う CFP に応じ続けます。別々の CFP には、並行に応じます。 */
  def respond[F[_]](template: MessageTemplate)(
      contractor: Contractor[F]
  ): Dialogue[F, Nothing] =
    Responding.each(template)(bid(contractor))

  private def bid[F[_]](
      contractor: Contractor[F]
  )(cfp: AclMessage): Dialogue[F, Unit] =
    Responding
      .answer(cfp)(contractor.propose(cfp))
      .flatMap(sent => {
        if (sent.performative == Performative.Propose)
          decided(contractor, cfp, sent)
        else Dialogue.unit
      })

  private def decided[F[_]](
      contractor: Contractor[F],
      cfp: AclMessage,
      proposal: AclMessage
  ): Dialogue[F, Unit] =
    Dialogue
      .receive[F](
        Responding.next(cfp, proposal) && MessageTemplate(message => {
          answers.contains(message.performative)
        }),
        proposal.replyBy
      )
      .flatMap({
        case Some(accept @ Performative.AcceptProposal(_)) =>
          Responding
            .answer(accept)(contractor.perform(proposal, accept))
            .map(_ => ())
        case Some(again @ Performative.Cfp(_)) => bid(contractor)(again)
        case other => Dialogue.perform(contractor.lost(proposal, other))
      })

  private val answers: Set[Performative] =
    Set(
      Performative.AcceptProposal,
      Performative.RejectProposal,
      Performative.Cfp
    )
}

/** [[ContractNet]] で仕事を引き受ける側です。 */
trait Contractor[F[_]] {

  /** CFP に、PROPOSE か REFUSE で答えます。PROPOSE に `replyBy` を付けると、そこまでに返信が無ければ、取り下げます。 */
  def propose(cfp: AclMessage): F[AclMessage]

  /** 提案が受け入れられたので、仕事をして、INFORM か FAILURE で結果を返します。 */
  def perform(proposal: AclMessage, accept: AclMessage): F[AclMessage]

  /** 提案が選ばれませんでした。期限を過ぎたら、`answer` は `None` です。 */
  def lost(proposal: AclMessage, answer: Option[AclMessage]): F[Unit]
}
