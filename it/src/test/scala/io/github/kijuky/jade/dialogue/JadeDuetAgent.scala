package io.github.kijuky.jade.dialogue

import jade.core.AID
import jade.core.behaviours.OneShotBehaviour
import jade.core.behaviours.SequentialBehaviour
import jade.domain.FIPANames
import jade.lang.acl.ACLMessage
import jade.lang.acl.MessageTemplate
import jade.proto.AchieveREInitiator
import jade.proto.ContractNetInitiator
import jade.proto.ProposeInitiator
import jade.proto.SubscriptionInitiator
import jade.proto.TwoPhConstants
import jade.proto.TwoPhInitiator

import java.util.Vector as JVector
import scala.collection.mutable
import scala.concurrent.Promise

/** JADE の `jade.proto` で書いた、[[Duet]] の相手です。
  *
  * 始めから 5 つのプロトコルに応じます。`go 名前` を受け取ると、その相手に 5 つの対話を順に始め、結果を `report` に入れます。
  *
  * @param cancelled 購読を取り消されると完了します
  */
private[jade] final class JadeDuetAgent(
    report: Promise[String],
    cancelled: Promise[String]
) extends JadeResponders(cancelled) {
  private val heard = mutable.Buffer.empty[String]

  private def hear(message: ACLMessage): Unit = {
    heard.append(message.getContent)
  }

  override protected def setup(): Unit = {
    super.setup()
    addBehaviour(Waiting())
  }

  private class Waiting extends OneShotBehaviour {
    override def action(): Unit = {
      val go = MessageTemplate.MatchProtocol("go")
      Option(receive(go)).fold({
        block()
        addBehaviour(Waiting())
      })(message => {
        addBehaviour(initiating(AID(message.getContent, AID.ISLOCALNAME)))
      })
    }
  }

  private def initiating(peer: AID): SequentialBehaviour = {
    def first(protocol: String, performative: Int, content: String) = {
      val message = ACLMessage(performative)
      message.addReceiver(peer)
      message.setProtocol(protocol)
      message.setContent(content)
      message
    }
    val all = SequentialBehaviour(this)
    all.addSubBehaviour(
      Requesting(
        first(
          FIPANames.InteractionProtocol.FIPA_REQUEST,
          ACLMessage.REQUEST,
          "it"
        )
      )
    )
    all.addSubBehaviour(
      Hiring(
        first(
          FIPANames.InteractionProtocol.FIPA_CONTRACT_NET,
          ACLMessage.CFP,
          "job"
        )
      )
    )
    all.addSubBehaviour(
      Offering(
        first(
          FIPANames.InteractionProtocol.FIPA_PROPOSE,
          ACLMessage.PROPOSE,
          "a"
        )
      )
    )
    all.addSubBehaviour(
      Following(
        first(
          FIPANames.InteractionProtocol.FIPA_SUBSCRIBE,
          ACLMessage.SUBSCRIBE,
          "news"
        )
      )
    )
    all.addSubBehaviour(
      Committing(
        first(TwoPhConstants.JADE_TWO_PHASE_COMMIT, ACLMessage.CFP, "tx")
      )
    )
    all.addSubBehaviour(new OneShotBehaviour() {
      override def action(): Unit = {
        report.success(heard.mkString("; "))
      }
    })
    all
  }

  private class Requesting(request: ACLMessage)
      extends AchieveREInitiator(this, request) {
    override protected def handleInform(inform: ACLMessage): Unit =
      hear(inform)
  }

  private class Hiring(cfp: ACLMessage)
      extends ContractNetInitiator(this, cfp) {
    override protected def handlePropose(
        propose: ACLMessage,
        acceptances: JVector[?]
    ): Unit = {
      acceptances
        .asInstanceOf[JVector[ACLMessage]]
        .add(reply(propose, ACLMessage.ACCEPT_PROPOSAL, ""))
      ()
    }

    override protected def handleInform(inform: ACLMessage): Unit =
      hear(inform)
  }

  private class Offering(proposal: ACLMessage)
      extends ProposeInitiator(this, proposal) {
    override protected def handleAcceptProposal(accept: ACLMessage): Unit =
      hear(accept)
  }

  private class Following(subscription: ACLMessage)
      extends SubscriptionInitiator(this, subscription) {
    override protected def handleInform(inform: ACLMessage): Unit = {
      hear(inform)
      cancel(inform.getSender, true)
    }
  }

  private class Committing(cfp: ACLMessage) extends TwoPhInitiator(this, cfp) {
    override protected def handlePh2Inform(inform: ACLMessage): Unit =
      hear(inform)
  }
}
