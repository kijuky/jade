package io.github.kijuky.jade.scaladsl

import jade.core.AID
import jade.lang.acl.ACLMessage

object Message {

  /** メッセージを作ります。空文字列と `None` の項目は設定しません。 */
  def apply(
      performative: Performative,
      receivers: Seq[AID] = Nil,
      content: String = "",
      protocol: Option[Protocol] = None,
      ontology: String = "",
      language: String = "",
      conversationId: String = ""
  ): ACLMessage = {
    val message = ACLMessage(performative.code)
    receivers.foreach(message.addReceiver)
    protocol.foreach(p => message.setProtocol(p.fipaName))
    set(content, message.setContent)
    set(ontology, message.setOntology)
    set(language, message.setLanguage)
    set(conversationId, message.setConversationId)
    message
  }

  private def set(value: String, setter: String => Unit): Unit = {
    if (value.nonEmpty) setter(value)
  }
}
