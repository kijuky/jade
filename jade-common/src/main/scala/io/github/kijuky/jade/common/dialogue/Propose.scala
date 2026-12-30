package io.github.kijuky.jade.common.dialogue

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.MessageTemplate
import io.github.kijuky.jade.common.model.Performative

/** 自分がすることを提案して、受け入れるかを尋ねるプロトコル（fipa-propose）です。
  *
  * JADE の `ProposeInitiator` と `ProposeResponder` にあたり、互いに通信できます。
  */
object Propose {
  private val expected =
    Expectation.once({ case Performative.Propose =>
      Set(Performative.AcceptProposal, Performative.RejectProposal)
    })

  /** `proposal` を宛先の全員に送り、`proposal.replyBy` まで返信を待ちます。 */
  def offer[F[_]](proposal: AclMessage): Dialogue[F, Replies] =
    Exchange[F](expected, None).run(Seq(proposal), _ => true).map(_.all)

  /** `template` に合う提案に、`decide` の返す ACCEPT_PROPOSAL か REJECT_PROPOSAL で答え続けます。 */
  def respond[F[_]](
      template: MessageTemplate
  )(decide: AclMessage => F[AclMessage]): Dialogue[F, Nothing] =
    AchieveRE.answer(template)(decide)
}
