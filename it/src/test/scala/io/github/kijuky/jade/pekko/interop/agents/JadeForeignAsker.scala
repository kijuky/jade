package io.github.kijuky.jade.pekko.interop.agents

import jade.core.AID
import jade.core.Agent
import jade.core.behaviours.CyclicBehaviour
import jade.lang.acl.ACLMessage

/** 引数の名前とアドレスの相手に尋ねて、返事の内容を judge に通知します。 */
class JadeForeignAsker extends Agent {

  override protected def setup(): Unit = {
    val arguments = getArguments.map(_.toString)
    val peer = AID(arguments(0), AID.ISGUID)
    peer.addAddresses(arguments(1))
    val request = ACLMessage(ACLMessage.REQUEST)
    request.addReceiver(peer)
    request.setContent("hello")
    send(request)
    addBehaviour(Reporting())
  }

  private class Reporting extends CyclicBehaviour {
    override def action(): Unit = {
      Option(receive()).fold(block())(reply => {
        val report = ACLMessage(ACLMessage.INFORM)
        report.addReceiver(AID("judge", AID.ISLOCALNAME))
        report.setContent(reply.getContent)
        send(report)
      })
    }
  }
}
