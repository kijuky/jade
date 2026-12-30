package io.github.kijuky.jade.mtp

import io.github.kijuky.jade.pekko.interop.JadeRequests
import jade.core.AID
import jade.core.ContainerID
import jade.core.behaviours.OneShotBehaviour
import jade.domain.JADEAgentManagement.InstallMTP
import jade.domain.JADEAgentManagement.UninstallMTP
import jade.lang.acl.ACLMessage
import jade.lang.acl.MessageTemplate

/** JADE の AMS に、別のコンテナーの IIOP の MTP を足させて、外の `answerer@corba` に尋ね、またやめさせます。結果は judge に送ります。
  *
  * 引数は、MTP を足すコンテナー、待ち受けるアドレス、`answerer` のアドレスです。
  */
class JadeMtpAgent extends JadeRequests {

  override def setup(): Unit = {
    registerManagement()
    val arguments = getArguments.map(_.toString)
    val container = ContainerID()
    container.setName(arguments(0))
    val address = arguments(1)
    val peer = arguments(2)
    val install = InstallMTP()
    install.setContainer(container)
    install.setAddress(address)
    install.setClassName("jade.mtp.iiop.MessageTransportProtocol")
    val uninstall = UninstallMTP()
    uninstall.setContainer(container)
    uninstall.setAddress(address)
    addBehaviour(new OneShotBehaviour(this) {
      override def action(): Unit = {
        val unknown = InstallMTP()
        unknown.setContainer(container)
        unknown.setAddress(address)
        unknown.setClassName("java.lang.String")
        val steps =
          Seq(
            ask(peer),
            request(unknown),
            request(install),
            ask(peer),
            request(uninstall),
            request(uninstall),
            ask(peer)
          )
        val report = ACLMessage(ACLMessage.INFORM)
        report.addReceiver(AID("judge", AID.ISLOCALNAME))
        report.setContent(steps.mkString(" "))
        send(report)
      }
    })
  }

  private def ask(address: String): String = {
    val peer = AID("answerer@corba", AID.ISGUID)
    peer.addAddresses(address)
    val question = ACLMessage(ACLMessage.REQUEST)
    question.addReceiver(peer)
    question.setContent("hello")
    send(question)
    val answers =
      MessageTemplate.or(
        MessageTemplate.MatchSender(peer),
        MessageTemplate.MatchPerformative(ACLMessage.FAILURE)
      )
    Option(blockingReceive(answers, 20000)).fold("none")(reply => {
      if (reply.getPerformative == ACLMessage.FAILURE) "unreachable"
      else reply.getContent
    })
  }
}
