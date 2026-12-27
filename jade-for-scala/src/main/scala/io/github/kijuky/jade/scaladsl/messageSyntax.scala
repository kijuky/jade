package io.github.kijuky.jade.scaladsl

import jade.core.AID
import jade.lang.acl.ACLMessage

import java.time.Instant
import scala.jdk.CollectionConverters.*

// JADE は未設定の項目を null で返すので、Option にして返します
extension (message: ACLMessage) {
  def performative: Option[Performative] =
    Performative.of(message.getPerformative)

  def protocol: Option[Protocol] =
    Option(message.getProtocol).flatMap(Protocol.of)

  def content: Option[String] =
    Option(message.getContent)

  def sender: Option[AID] =
    Option(message.getSender)

  def receivers: Seq[AID] =
    message.getAllReceiver.toSeq[AID]

  def ontology: Option[String] =
    Option(message.getOntology)

  def language: Option[String] =
    Option(message.getLanguage)

  def conversationId: Option[String] =
    Option(message.getConversationId)

  def replyBy: Option[Instant] =
    Option(message.getReplyByDate).map(_.toInstant)

  def userParameters: Map[String, String] = {
    val parameters = message.getAllUserDefinedParameters.asScala
    parameters.map((k, v) => k.toString -> v.toString).toMap
  }

  /** このメッセージへの返信を作ります。宛先と会話の ID などは JADE が引き継ぎます。 */
  def reply(performative: Performative, content: String = ""): ACLMessage = {
    val reply = message.createReply(performative.code)
    Option.when(content.nonEmpty)(content).foreach(reply.setContent)
    reply
  }
}
