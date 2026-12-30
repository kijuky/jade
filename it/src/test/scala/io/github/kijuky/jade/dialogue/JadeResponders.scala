package io.github.kijuky.jade.dialogue

import jade.core.Agent
import jade.domain.FIPANames
import jade.lang.acl.ACLMessage
import jade.lang.acl.MessageTemplate
import jade.proto.AchieveREResponder
import jade.proto.ContractNetResponder
import jade.proto.ProposeResponder
import jade.proto.SubscriptionResponder
import jade.proto.TwoPhResponder

import scala.concurrent.Promise

/** 始めから 5 つのプロトコルに応じるエージェントです。
  *
  * @param cancelled 購読を取り消されると完了します
  */
private[dialogue] abstract class JadeResponders(cancelled: Promise[String])
    extends Agent {

  protected def reply(
      to: ACLMessage,
      performative: Int,
      content: String
  ): ACLMessage = {
    val made = to.createReply()
    made.setPerformative(performative)
    made.setContent(content)
    made
  }

  private def on(protocol: String, performative: Int): MessageTemplate =
    MessageTemplate.and(
      MessageTemplate.MatchProtocol(protocol),
      MessageTemplate.MatchPerformative(performative)
    )

  override protected def setup(): Unit = {
    addBehaviour(Requested())
    addBehaviour(Bidding())
    addBehaviour(Deciding())
    addBehaviour(Publishing())
    addBehaviour(Joining())
  }

  private class Requested
      extends AchieveREResponder(
        this,
        on(FIPANames.InteractionProtocol.FIPA_REQUEST, ACLMessage.REQUEST)
      ) {
    override protected def handleRequest(request: ACLMessage): ACLMessage =
      reply(request, ACLMessage.AGREE, "")

    override protected def prepareResultNotification(
        request: ACLMessage,
        response: ACLMessage
    ): ACLMessage =
      reply(request, ACLMessage.INFORM, s"did ${request.getContent}")
  }

  private class Bidding
      extends ContractNetResponder(
        this,
        on(FIPANames.InteractionProtocol.FIPA_CONTRACT_NET, ACLMessage.CFP)
      ) {
    override protected def handleCfp(cfp: ACLMessage): ACLMessage =
      reply(cfp, ACLMessage.PROPOSE, "10")

    override protected def handleAcceptProposal(
        cfp: ACLMessage,
        propose: ACLMessage,
        accept: ACLMessage
    ): ACLMessage =
      reply(accept, ACLMessage.INFORM, s"built for ${propose.getContent}")
  }

  private class Deciding
      extends ProposeResponder(
        this,
        on(FIPANames.InteractionProtocol.FIPA_PROPOSE, ACLMessage.PROPOSE)
      ) {
    override protected def prepareResponse(propose: ACLMessage): ACLMessage =
      reply(propose, ACLMessage.ACCEPT_PROPOSAL, "ok")
  }

  /** 受け付けると、通知を 2 つ送ります。 */
  private class Publishing
      extends SubscriptionResponder(
        this,
        SubscriptionResponder.createMessageTemplate(ACLMessage.SUBSCRIBE)
      ) {
    override protected def handleSubscription(
        subscription: ACLMessage
    ): ACLMessage = {
      val created = createSubscription(subscription)
      Seq("first", "last").foreach(content => {
        val notice = ACLMessage(ACLMessage.INFORM)
        notice.setContent(content)
        created.notify(notice)
      })
      reply(subscription, ACLMessage.AGREE, "")
    }

    override protected def handleCancel(cancel: ACLMessage): ACLMessage = {
      cancelled.trySuccess(getSubscription(cancel).getMessage.getContent)
      super.handleCancel(cancel)
    }
  }

  private class Joining
      extends TwoPhResponder(this, TwoPhResponder.createMessageTemplate()) {
    override protected def handleCfp(cfp: ACLMessage): ACLMessage =
      reply(cfp, ACLMessage.PROPOSE, "")

    override protected def handleQueryIf(query: ACLMessage): ACLMessage =
      reply(query, ACLMessage.CONFIRM, "")

    override protected def handleAcceptProposal(
        accept: ACLMessage
    ): ACLMessage =
      reply(accept, ACLMessage.INFORM, "committed")

    override protected def handleRejectProposal(
        reject: ACLMessage
    ): ACLMessage =
      reply(reject, ACLMessage.INFORM, "aborted")
  }
}
