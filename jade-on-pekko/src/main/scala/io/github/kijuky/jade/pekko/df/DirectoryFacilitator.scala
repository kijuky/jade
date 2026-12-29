package io.github.kijuky.jade.pekko.df

import io.github.kijuky.jade.common.acl.ManagementContent
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentName
import io.github.kijuky.jade.common.model.ConversationId
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.common.model.Performative
import io.github.kijuky.jade.pekko.AgentContext
import io.github.kijuky.jade.pekko.PekkoAgent
import io.github.kijuky.jade.pekko.df.federation.FederatedSearch
import io.github.kijuky.jade.pekko.df.federation.Federation
import io.github.kijuky.jade.pekko.df.federation.Iterations
import org.apache.pekko.actor.typed.Behavior
import org.apache.pekko.actor.typed.SupervisorStrategy
import org.apache.pekko.actor.typed.scaladsl.Behaviors

import java.time.Clock
import scala.concurrent.duration.*

/** `df` という名前で動かす、DF（黄色いページ）のエージェントです。登録と解除と検索に答えます。 */
private[pekko] object DirectoryFacilitator {
  val localName: LocalName = LocalName("df")

  /** @param limit 1 回の検索で返す件数の上限です
    * @param clock 登録の期限が過ぎたかを判定する時計です
    */
  def agent(limit: Int)(using clock: Clock): PekkoAgent =
    PekkoAgent(context => {
      val behavior =
        Behaviors.withTimers[AclMessage](timers => {
          def serve(state: DfState): Behavior[AclMessage] =
            Behaviors.receiveMessage[AclMessage](message => {
              val outcome = answer(state, context, message, limit)
              outcome.replies.foreach(context.send)
              outcome.waiting.foreach((conversation, wait) => {
                timers.startSingleTimer(
                  conversation,
                  AclMessage(Performative.Failure)
                    .copy(
                      conversationId = ConversationId(conversation),
                      inReplyTo = FederatedSearch.TimedOut
                    ),
                  wait.toMillis.millis
                )
              })
              serve(outcome.state)
            })
          serve(DfState(Catalog(), Federation.Empty, Iterations.Empty))
        })
      // 依頼 1 件の例外で DF が止まらないように、状態を残して続けます
      Behaviors.supervise(behavior).onFailure(SupervisorStrategy.resume)
    })

  private def answer(
      state: DfState,
      context: AgentContext,
      message: AclMessage,
      limit: Int
  )(using clock: Clock): Outcome =
    if (state.federation.pending.contains(message.conversationId)) {
      FederatedSearch.collect(state, message)
    } else if (
      message.protocol == Iterations.Protocol &&
      message.performative == Performative.Cancel
    ) {
      val left = state.iterations.cancel(message)
      Outcome(state.copy(iterations = left), Nil, None)
    } else {
      message.performative match {
        case Performative.Subscribe =>
          updated(state, subscribe(state.catalog, message))
        case Performative.Cancel =>
          val done =
            message.reply(
              Performative.Inform,
              ManagementContent.done(message.content.trim.drop(1).dropRight(1))
            )
          val left = state.catalog.unsubscribe(message)
          Outcome(state.copy(catalog = left), Seq(done), None)
        // 通知が届かなければ AMS が failure を返すので、その購読はやめます
        case Performative.Failure =>
          val left = state.catalog.drop(message.conversationId)
          Outcome(state.copy(catalog = left), Nil, None)
        case _ => request(state, context, message, limit)
      }
    }

  private def updated(
      state: DfState,
      result: (Catalog, Seq[AclMessage])
  ): Outcome = {
    val (catalog, replies) = result
    Outcome(state.copy(catalog = catalog), replies, None)
  }

  private def request(
      state: DfState,
      context: AgentContext,
      message: AclMessage,
      limit: Int
  )(using clock: Clock): Outcome =
    DfCodec
      .readRequest(message.content)
      .fold(
        problem => {
          Outcome(state, Seq(DfReplies.notUnderstood(message, problem)), None)
        },
        request => {
          if (request.operation == Operation.Search) {
            FederatedSearch
              .search(state, context, message, request, limit)
          } else {
            val result = change(state.catalog, message, request)
            updated(state, result)
          }
        }
      )

  private def change(
      catalog: Catalog,
      message: AclMessage,
      request: DfCodec.Request
  ): (Catalog, Seq[AclMessage]) = {
    val description = request.description
    val key =
      AgentName.key(description.agent.orElse(message.sender).fold("")(_.name))
    val answer =
      request.operation match {
        case Operation.Register => catalog.register(key, description)
        case Operation.Modify   => catalog.modify(key, description)
        case _                  => catalog.deregister(key)
      }
    answer.fold(
      reason => (catalog, Seq(DfReplies.failure(message, request, reason))),
      (next, notices) => {
        val done = message.reply(Performative.Inform, DfCodec.done(request))
        (next, done +: notices)
      }
    )
  }

  private def subscribe(
      catalog: Catalog,
      message: AclMessage
  ): (Catalog, Seq[AclMessage]) =
    DfCodec
      .readSubscription(message.content)
      .fold(
        problem => (catalog, Seq(DfReplies.notUnderstood(message, problem))),
        (iota, wanted) => catalog.subscribe(message, iota, wanted)
      )
}
