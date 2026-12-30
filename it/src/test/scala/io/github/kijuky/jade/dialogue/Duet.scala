package io.github.kijuky.jade.dialogue

import io.github.kijuky.jade.common.dialogue.AchieveRE
import io.github.kijuky.jade.common.dialogue.ContractNet
import io.github.kijuky.jade.common.dialogue.Contractor
import io.github.kijuky.jade.common.dialogue.Dialogue
import io.github.kijuky.jade.common.dialogue.FipaProtocol
import io.github.kijuky.jade.common.dialogue.Participant
import io.github.kijuky.jade.common.dialogue.Propose
import io.github.kijuky.jade.common.dialogue.Publisher
import io.github.kijuky.jade.common.dialogue.Replies
import io.github.kijuky.jade.common.dialogue.Subscription
import io.github.kijuky.jade.common.dialogue.TwoPhaseCommit
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.MessageTemplate
import io.github.kijuky.jade.common.model.Performative

import java.time.Duration
import java.util.concurrent.LinkedBlockingQueue

/** どのランタイムでも同じ対話をする、JADE の相手役です。
  *
  * @param pure 処理の型 `F` の値を作ります
  */
private[jade] final class Duet[F[_]](pure: [A] => (() => A) => F[A]) {

  /** JADE が購読を取り消したことが入ります。 */
  val cancelled: LinkedBlockingQueue[String] = LinkedBlockingQueue()

  private def answer(message: => AclMessage): F[AclMessage] =
    pure(() => message)

  private def on(
      protocol: String,
      performative: Performative
  ): MessageTemplate =
    MessageTemplate.protocol(protocol) &&
      MessageTemplate.performative(performative)

  /** JADE から始まる対話に応じます。 */
  val responders: Seq[Dialogue[F, Nothing]] =
    Seq(
      AchieveRE.respond[F](on(FipaProtocol.Request, Performative.Request))(
        request => pure(() => Some(request.reply(Performative.Agree)))
      )(request => {
        answer(request.reply(Performative.Inform, s"did ${request.content}"))
      }),
      ContractNet.respond(on(FipaProtocol.ContractNet, Performative.Cfp))(
        Building()
      ),
      Propose.respond[F](on(FipaProtocol.Propose, Performative.Propose))(
        proposal => answer(proposal.reply(Performative.AcceptProposal, "ok"))
      ),
      Subscription.respond(
        on(FipaProtocol.Subscribe, Performative.Subscribe)
      )(News()),
      TwoPhaseCommit.respond(
        on(FipaProtocol.TwoPhaseCommit, Performative.Cfp)
      )(Committing())
    )

  private class Building extends Contractor[F] {
    override def propose(cfp: AclMessage): F[AclMessage] =
      answer(cfp.reply(Performative.Propose, "10"))

    override def perform(
        proposal: AclMessage,
        accept: AclMessage
    ): F[AclMessage] =
      answer(
        accept.reply(Performative.Inform, s"built for ${proposal.content}")
      )

    override def lost(
        proposal: AclMessage,
        answer: Option[AclMessage]
    ): F[Unit] =
      pure(() => ())
  }

  private class News extends Publisher[F] {
    override def admit(subscription: AclMessage): F[AclMessage] =
      answer(subscription.reply(Performative.Inform, "news"))

    override def ended(subscription: AclMessage): F[Unit] =
      pure(() => cancelled.put(subscription.content))
  }

  private class Committing extends Participant[F] {
    override def propose(cfp: AclMessage): F[AclMessage] =
      answer(cfp.reply(Performative.Propose))

    override def prepare(query: AclMessage): F[AclMessage] =
      answer(query.reply(Performative.Confirm))

    override def commit(accept: AclMessage): F[AclMessage] =
      answer(accept.reply(Performative.Inform, "committed"))

    override def abort(reject: AclMessage): F[AclMessage] =
      answer(reject.reply(Performative.Inform, "aborted"))
  }

  /** こちらから JADE の `peer` に、5 つの対話を順に始めます。結果を 1 行にして返します。 */
  def initiate(peer: AgentId): Dialogue[F, String] = {
    def first(
        protocol: String,
        performative: Performative,
        content: String
    ): AclMessage =
      AclMessage(performative, Seq(peer), content).copy(protocol = protocol)
    for {
      requested <-
        AchieveRE.request[F](
          first(FipaProtocol.Request, Performative.Request, "it")
        )
      built <-
        ContractNet.call[F](
          first(FipaProtocol.ContractNet, Performative.Cfp, "job")
        )(offers => {
          pure(() => {
            offers
              .of(Performative.Propose)
              .map(_.reply(Performative.AcceptProposal))
          })
        })
      proposed <-
        Propose.offer[F](first(FipaProtocol.Propose, Performative.Propose, "a"))
      refused <-
        Subscription.follow[F](
          first(FipaProtocol.Subscribe, Performative.Subscribe, "news")
        )(notice => pure(() => notice.content != "last"))
      committed <-
        TwoPhaseCommit.commit[F](
          first(FipaProtocol.TwoPhaseCommit, Performative.Cfp, "tx"),
          Duration.ofSeconds(10)
        )
    } yield Seq(
      told(requested),
      told(built),
      told(proposed),
      refused.fold("followed")(_.content),
      committed match {
        case TwoPhaseCommit.Outcome.Committed(replies) => told(replies)
        case TwoPhaseCommit.Outcome.Aborted(replies)   =>
          s"aborted ${told(replies)}"
      }
    ).mkString("; ")
  }

  private def told(replies: Replies): String =
    replies.replies
      .map(reply => s"${reply.performative} ${reply.content}".trim)
      .mkString(", ")
}

private[jade] object Duet {

  /** [[Duet.initiate]] が JADE の [[JadeDuetAgent]] と話した結果です。 */
  val Initiated: String =
    "Agree, Inform did it; Inform built for 10; AcceptProposal ok; followed; Inform committed"

  /** [[JadeDuetAgent]] が [[Duet.responders]] と話した結果です。 */
  val Responded: String =
    "did it; built for 10; ok; news; committed"
}
