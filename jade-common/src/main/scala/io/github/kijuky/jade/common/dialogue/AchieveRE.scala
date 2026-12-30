package io.github.kijuky.jade.common.dialogue

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.MessageTemplate
import io.github.kijuky.jade.common.model.Performative

/** 依頼して、結果を受け取るプロトコル（fipa-request、fipa-query など）です。
  *
  * JADE の `AchieveREInitiator` と `AchieveREResponder` にあたり、互いに通信できます。
  */
object AchieveRE {

  /** `request` を宛先の全員に送り、全員の結果を待ちます。
    *
    * AGREE を返した相手の結果は、期限なしで待ちます。`request.replyBy` は、最初の返信の期限です。
    * 同じ会話で続けて依頼するには、結果のメッセージへの返信を、もう一度渡します。
    */
  def request[F[_]](request: AclMessage): Dialogue[F, Replies] =
    ask(request, None)

  /** 返信が届くたびに `watch` を呼びます。 */
  def request[F[_]](
      request: AclMessage,
      watch: AclMessage => F[Unit]
  ): Dialogue[F, Replies] =
    ask(request, Some(watch))

  private def ask[F[_]](
      request: AclMessage,
      watch: Option[AclMessage => F[Unit]]
  ): Dialogue[F, Replies] =
    Exchange(expected, watch).run(Seq(request), _ => true).map(_.all)

  private val expected: Expectation =
    new Expectation {
      private val closing =
        Expectation.problems ++ Set(Performative.Inform, Performative.Refuse)

      override def closes(sent: Performative, reply: Performative): Boolean =
        closing(reply)

      override def holds(reply: Performative): Boolean =
        reply == Performative.Agree
    }

  /** `template` に合う依頼に答え続けます。別々の依頼には、並行に答えます。
    *
    * @param decide 引き受けるかを、AGREE や REFUSE で返します。`None` なら、返信せずに結果だけを送ります
    * @param achieve 引き受けた依頼の結果を、INFORM や FAILURE で返します
    */
  def respond[F[_]](template: MessageTemplate)(
      decide: AclMessage => F[Option[AclMessage]]
  )(achieve: AclMessage => F[AclMessage]): Dialogue[F, Nothing] =
    Responding.each(template)(request => {
      def result: Dialogue[F, Unit] =
        Responding.answer(request)(achieve(request)).map(_ => ())
      Dialogue
        .attempt[F, Option[AclMessage]](decide(request))
        .flatMap(
          _.fold(
            Responding.refuse(request, _),
            _.fold(result)(response => {
              Responding
                .reply[F](request, response)
                .flatMap(sent => {
                  if (sent.performative == Performative.Agree) result
                  else Dialogue.unit
                })
            })
          )
        )
    })

  /** 引き受けるかを返信せずに、結果だけを返します。 */
  def answer[F[_]](template: MessageTemplate)(
      achieve: AclMessage => F[AclMessage]
  ): Dialogue[F, Nothing] =
    Responding.each(template)(request => {
      Responding.answer(request)(achieve(request)).map(_ => ())
    })
}
