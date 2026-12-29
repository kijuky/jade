package io.github.kijuky.jade.common.delivery

import io.github.kijuky.jade.common.acl.AgentIdentifier
import io.github.kijuky.jade.common.acl.Expression
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.AgentName
import io.github.kijuky.jade.common.model.Performative

/** 届けられなかったことを、送り主に知らせるメッセージです（FIPA の SC00067 の 3.3.11）。 */
private[jade] object DeliveryFailure {

  /** この利用者定義の項目が `true` のメッセージは、届かなくても知らせません。JADE の項目です。 */
  val IgnoreFailure = "JADE-ignore-failure"

  /** 送り主の無いものと、AMS が送ったものには返しません。返し続けないためです。 */
  def of(
      message: AclMessage,
      ams: AgentId,
      reason: String
  ): Option[AclMessage] = {
    val quiet = message.userParameters.get(IgnoreFailure).contains("true")
    message.sender
      .filterNot(sender => {
        quiet || sender.localName.equalsIgnoreCase(AgentName.Ams)
      })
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
}
