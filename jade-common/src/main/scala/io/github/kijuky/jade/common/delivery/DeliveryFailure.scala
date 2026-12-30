package io.github.kijuky.jade.common.delivery

import io.github.kijuky.jade.common.acl.AgentIdentifier
import io.github.kijuky.jade.common.acl.Expression
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.AgentName
import io.github.kijuky.jade.common.model.Performative

/** 届けられなかったことを、送信者に通知するメッセージです（FIPA の SC00067 の 3.3.11）。 */
private[jade] object DeliveryFailure {

  /** このユーザー定義の項目が `true` のメッセージは、届かなくても通知しません。JADE の項目です。 */
  val IgnoreFailure = "JADE-ignore-failure"

  /** 届かなければ通知するものです。送信者の無いものと、AMS が送ったものには返しません。返し続けないためです。 */
  def notifies(message: AclMessage): Boolean =
    !message.userParameters.get(IgnoreFailure).contains("true") &&
      message.sender.exists(!_.localName.equalsIgnoreCase(AgentName.Ams))

  /** [[notifies]] でないものには返しません。 */
  def of(
      message: AclMessage,
      ams: AgentId,
      reason: String
  ): Option[AclMessage] =
    message.sender
      .filter(_ => notifies(message))
      .map(sender => {
        val failed =
          Expression.list(
            "action",
            Seq(
              AgentIdentifier.write(ams),
              Expression.list("ACLMessage", Nil)
            )
          )
        val error =
          Expression.list("internal-error", Seq(Expression.Atom(reason)))
        message
          .reply(
            Performative.Failure,
            Expression.Group(Seq(failed, error)).render
          )
          .copy(
            sender = Some(ams),
            receivers = Seq(sender),
            language = "fipa-sl",
            ontology = "FIPA-Agent-Management"
          )
      })
}
