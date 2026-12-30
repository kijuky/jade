package io.github.kijuky.jade.common.dialogue

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.ConversationId
import io.github.kijuky.jade.common.model.MessageTemplate
import io.github.kijuky.jade.common.model.Performative
import io.github.kijuky.jade.common.model.ReplyId

/** 購読して、通知を受け取り続けるプロトコル（fipa-subscribe）です。
  *
  * JADE の `SubscriptionInitiator` と `SubscriptionResponder` にあたり、互いに通信できます。
  */
object Subscription {

  /** `subscription` を宛先の 1 人に送り、通知が届くたびに `notified` を呼びます。
    *
    * `notified` が `false` を返すと、CANCEL を送って購読をやめます。通知を待つあいだにやめるには、[[stop]] のメッセージを自分に送ります。
    *
    * @return 購読を断られたら、その返信です。自分でやめたときと、期限までに返信が無いときは `None` です
    */
  def follow[F[_]](
      subscription: AclMessage
  )(notified: AclMessage => F[Boolean]): Dialogue[F, Option[AclMessage]] =
    Dialogue
      .stamp[F]
      .flatMap((id, _) => {
        val conversation =
          if (subscription.conversationId.nonEmpty) subscription.conversationId
          else ConversationId(s"C-$id")
        val sent =
          subscription
            .copy(
              conversationId = conversation,
              replyWith = ReplyId(s"R-$id")
            )
        Dialogue.send[F](sent).andThen(await(sent, true, notified))
      })

  /** `conversation` の購読を、通知を待つあいだにやめるためのメッセージです。購読している自分に送ります。 */
  def stop(conversation: ConversationId): AclMessage =
    AclMessage(Performative.Cancel).copy(conversationId = conversation)

  private def await[F[_]](
      sent: AclMessage,
      waiting: Boolean,
      notified: AclMessage => F[Boolean]
  ): Dialogue[F, Option[AclMessage]] = {
    val mine =
      MessageTemplate.conversationId(sent.conversationId) &&
        (MessageTemplate.inReplyTo(sent.replyWith) || stopping)
    Dialogue
      .receive[F](mine, sent.replyBy.filter(_ => waiting))
      .flatMap(_.fold(Dialogue.done(None))(heard(sent, notified)))
  }

  private def heard[F[_]](
      sent: AclMessage,
      notified: AclMessage => F[Boolean]
  )(message: AclMessage): Dialogue[F, Option[AclMessage]] =
    message.performative match {
      case Performative.Cancel => cancel(sent)
      case Performative.Agree  => await(sent, false, notified)
      case Performative.Refuse | Performative.NotUnderstood =>
        Dialogue.done(Some(message))
      case _ =>
        Dialogue
          .perform(notified(message))
          .flatMap(more => {
            if (more) await(sent, false, notified) else cancel(sent)
          })
    }

  private val stopping: MessageTemplate =
    MessageTemplate.performative(Performative.Cancel) &&
      MessageTemplate.replyWith(ReplyId(""))

  private val refusals: Set[Performative] =
    Set(Performative.Refuse, Performative.NotUnderstood)

  // JADE の cancel(receiver, true) と同じく、返信は求めません
  private def cancel[F[_]](sent: AclMessage): Dialogue[F, Option[AclMessage]] =
    Dialogue
      .send[F](
        sent.copy(
          performative = Performative.Cancel,
          content = "",
          byteContent = None,
          replyWith = ReplyId(""),
          replyBy = None
        )
      )
      .map(_ => None)

  /** `template` に合う購読を受け付け続けます。
    *
    * 通知は、受け付けた SUBSCRIBE に `reply` で返信を作り、いつでも送れます。
    */
  def respond[F[_]](template: MessageTemplate)(
      publisher: Publisher[F]
  ): Dialogue[F, Nothing] =
    Responding.each(template)(subscription => {
      Responding
        .answer(subscription)(publisher.admit(subscription))
        .flatMap(sent => {
          if (refusals(sent.performative)) Dialogue.unit
          else {
            val cancelled =
              Responding.next(subscription, sent) &&
                MessageTemplate.performative(Performative.Cancel)
            Dialogue
              .receive[F](cancelled)
              .flatMap(_ => Dialogue.perform(publisher.ended(subscription)))
          }
        })
    })
}

/** [[Subscription]] で通知する側です。 */
trait Publisher[F[_]] {

  /** 購読に、AGREE か REFUSE で答えます。最初の通知の INFORM で答えることもできます。 */
  def admit(subscription: AclMessage): F[AclMessage]

  /** 購読が取り消されました。もう通知しないようにします。 */
  def ended(subscription: AclMessage): F[Unit]
}
