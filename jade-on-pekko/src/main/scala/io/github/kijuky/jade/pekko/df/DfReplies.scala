package io.github.kijuky.jade.pekko.df

import io.github.kijuky.jade.pekko.acl.ManagementContent
import io.github.kijuky.jade.pekko.model.AclMessage
import io.github.kijuky.jade.pekko.model.Performative

/** DF が依頼を断る返事です。 */
private[df] object DfReplies {

  def failure(
      message: AclMessage,
      request: DfCodec.Request,
      reason: String
  ): AclMessage =
    message.reply(
      Performative.Failure,
      ManagementContent.error(request.action, reason)
    )

  def notUnderstood(message: AclMessage, problem: String): AclMessage =
    message.reply(Performative.NotUnderstood, problem)
}
