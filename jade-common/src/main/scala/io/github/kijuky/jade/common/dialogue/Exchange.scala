package io.github.kijuky.jade.common.dialogue

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.ConversationId
import io.github.kijuky.jade.common.model.MessageTemplate
import io.github.kijuky.jade.common.model.Performative
import io.github.kijuky.jade.common.model.ReplyId

import java.time.Instant

/** 何人かに送ったメッセージへの返信です。
  *
  * @param replies 順番どおりに届いた返信です。届いた順に並びます
  * @param silent 期限までに返信が無かった相手です
  */
final case class Replies(replies: Seq[AclMessage], silent: Seq[AgentId]) {

  def of(performative: Performative): Seq[AclMessage] =
    replies.filter(_.performative == performative)

  /** 全員が返信し、どれも `performatives` のどれかなら `true` です。 */
  def all(performatives: Performative*): Boolean =
    silent.isEmpty && replies.forall(reply => {
      performatives.contains(reply.performative)
    })
}

/** 送ったメッセージと、その返信です。
  *
  * @param silent 期限までに返信が無かった、送ったメッセージです
  */
private[dialogue] final case class Exchanged(
    replies: Seq[(AclMessage, AclMessage)],
    silent: Seq[AclMessage]
) {

  /** `sent` に合う、送ったメッセージへの返信だけにします。 */
  def to(sent: AclMessage => Boolean): Replies =
    Replies(
      replies.collect({ case (asked, reply) if sent(asked) => reply }),
      silent.filter(sent).flatMap(_.receivers)
    )

  def all: Replies =
    to(_ => true)
}

/** 送ったメッセージへの返信として、何を受け付けるかです。 */
private[dialogue] trait Expectation {

  /** `sent` への返信として、やり取りを終えるものです。 */
  def closes(sent: Performative, reply: Performative): Boolean

  /** 途中の返信です。この後も、終える返信を期限なしで待ちます。 */
  def holds(reply: Performative): Boolean
}

private[dialogue] object Expectation {

  /** 1 回の返信で終わるやり取りです。NOT_UNDERSTOOD と FAILURE は、いつも受け付けます。 */
  def once(
      closing: PartialFunction[Performative, Set[Performative]]
  ): Expectation =
    new Expectation {
      override def closes(sent: Performative, reply: Performative): Boolean =
        problems(reply) ||
          closing.lift(sent).exists(_.contains(reply))

      override def holds(reply: Performative): Boolean =
        false
    }

  val problems: Set[Performative] =
    Set(Performative.NotUnderstood, Performative.Failure)
}

/** 何人かに送り、全員の返信を待ちます。JADE の `Initiator` にあたります。
  *
  * 相手ごとに 1 通ずつ、別の `reply-with` を付けて送り、`in-reply-to` で返信を見分けます。
  * 順番に合わないメッセージは、JADE と同じく読み捨てます。
  *
  * @param watch あれば、順番に合うメッセージが届くたびに呼びます
  */
private[dialogue] final class Exchange[F[_]](
    expected: Expectation,
    watch: Option[AclMessage => F[Unit]]
) {
  private case class Session(sent: AclMessage, held: Boolean)
  private case class State(
      conversation: ConversationId,
      until: Option[Instant],
      open: Map[ReplyId, Session],
      replies: Vector[(AclMessage, AclMessage)],
      silent: Vector[AclMessage]
  )

  /** 返信を待つのは、`expectsReply` が `true` のメッセージだけです。ほかは送るだけです。 */
  def run(
      messages: Seq[AclMessage],
      expectsReply: Performative => Boolean
  ): Dialogue[F, Exchanged] =
    Dialogue
      .stamp[F]
      .flatMap((id, _) => {
        val conversation =
          messages
            .map(_.conversationId)
            .find(_.nonEmpty)
            .getOrElse(ConversationId(s"C-$id"))
        val each =
          messages
            .flatMap(message => {
              message.receivers.map(to => message.copy(receivers = Seq(to)))
            })
            .zipWithIndex
            .map((message, n) => {
              message.copy(
                conversationId = conversation,
                replyWith = ReplyId(s"R-$id-$n")
              )
            })
        val open =
          each
            .filter(message => expectsReply(message.performative))
            .map(message => message.replyWith -> Session(message, false))
            .toMap
        val until = each.flatMap(_.replyBy).minOption
        Dialogue
          .sendAll[F](each)
          .andThen(
            await(State(conversation, until, open, Vector.empty, Vector.empty))
          )
      })

  private def await(state: State): Dialogue[F, Exchanged] =
    if (state.open.isEmpty)
      Dialogue.done(Exchanged(state.replies, state.silent))
    else {
      val responding = state.open.values.exists(!_.held)
      Dialogue
        .receive[F](template(state), state.until.filter(_ => responding))
        .flatMap(_.fold(await(giveUp(state)))(heard(state, _)))
    }

  // 自分あてに送ったメッセージを、返信と取り違えないようにします
  private def template(state: State): MessageTemplate =
    MessageTemplate.conversationId(state.conversation) &&
      MessageTemplate(message => !state.open.contains(message.replyWith))

  // 途中の返信をした相手は、JADE と同じく、期限を過ぎても待ちます
  private def giveUp(state: State): State = {
    val (held, silent) = state.open.partition((_, session) => session.held)
    state.copy(
      open = held,
      silent = state.silent ++ silent.values.map(_.sent)
    )
  }

  private def heard(
      state: State,
      message: AclMessage
  ): Dialogue[F, Exchanged] =
    state.open
      .get(message.inReplyTo)
      .flatMap(advance(state, _, message))
      .fold(await(state))(next => {
        watch
          .fold(Dialogue.unit[F])(see => Dialogue.perform(see(message)))
          .andThen(await(next))
      })

  private def advance(
      state: State,
      session: Session,
      message: AclMessage
  ): Option[State] = {
    val key = session.sent.replyWith
    val got = state.copy(replies = state.replies :+ (session.sent, message))
    if (expected.closes(session.sent.performative, message.performative))
      Some(got.copy(open = state.open.removed(key)))
    else
      Option.when(!session.held && expected.holds(message.performative))(
        got.copy(open = state.open.updated(key, session.copy(held = true)))
      )
  }
}
