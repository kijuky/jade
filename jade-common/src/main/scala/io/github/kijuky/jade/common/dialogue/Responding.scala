package io.github.kijuky.jade.common.dialogue

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.MessageTemplate
import io.github.kijuky.jade.common.model.Performative
import io.github.kijuky.jade.common.model.ReplyId

import scala.util.Failure
import scala.util.Success

/** 応答する側に共通の手順です。JADE の `Responder` と `SSResponderDispatcher` にあたります。 */
private[dialogue] object Responding {

  /** `template` に合うメッセージが届くたびに、`session` を並行に始めます。終わりません。 */
  def each[F[_]](
      template: MessageTemplate
  )(session: AclMessage => Dialogue[F, Unit]): Dialogue[F, Nothing] =
    Dialogue.forever(
      Dialogue
        .receive[F](template)
        .flatMap(first => Dialogue.fork(session(first)))
    )

  /** `work` の返す返信を送り、送った返信を返します。
    *
    * `work` が失敗したら FAILURE を返して、対話も失敗します。理由は、相手には伝えません。
    */
  def answer[F[_]](
      to: AclMessage
  )(work: => F[AclMessage]): Dialogue[F, AclMessage] =
    Dialogue
      .attempt[F, AclMessage](work)
      .flatMap({
        case Success(answer) => reply(to, answer)
        case Failure(reason) => refuse(to, reason)
      })

  /** 返信を送り、送ったものを返します。`reply-with` が無ければ付けます。 */
  def reply[F[_]](
      to: AclMessage,
      answer: AclMessage
  ): Dialogue[F, AclMessage] =
    Dialogue
      .stamp[F]
      .flatMap((id, _) => {
        val sent = fit(to, answer, ReplyId(s"A-$id"))
        Dialogue.send[F](sent).map(_ => sent)
      })

  private[dialogue] def refuse[F[_], A](
      to: AclMessage,
      reason: Throwable
  ): Dialogue[F, A] =
    reply[F](to, to.reply(Performative.Failure))
      .andThen(Dialogue.failed(reason))

  // JADE の ReplySender と同じように、対話の項目をそろえます
  private def fit(
      to: AclMessage,
      answer: AclMessage,
      fresh: ReplyId
  ): AclMessage =
    answer.copy(
      conversationId = to.conversationId,
      inReplyTo = to.replyWith,
      protocol = to.protocol,
      replyWith = if (answer.replyWith.isEmpty) fresh else answer.replyWith,
      receivers =
        if (answer.receivers.isEmpty) to.reply(answer.performative).receivers
        else answer.receivers
    )

  /** `first` で始まった対話の、`last` を送った後の、相手のメッセージです。自分の送ったものには合いません。 */
  def next(first: AclMessage, last: AclMessage): MessageTemplate =
    MessageTemplate.conversationId(first.conversationId) &&
      first.sender.fold(MessageTemplate.any)(MessageTemplate.sender) &&
      !MessageTemplate.replyWith(last.replyWith)
}
