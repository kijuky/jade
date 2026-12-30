package io.github.kijuky.jade.pekko.df

import io.github.kijuky.jade.common.df.DfAnswers
import io.github.kijuky.jade.common.df.DfState
import io.github.kijuky.jade.common.df.DfStore
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.ConversationId
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.common.model.Performative
import io.github.kijuky.jade.pekko.PekkoAgent
import org.apache.pekko.actor.typed.Behavior
import org.apache.pekko.actor.typed.SupervisorStrategy
import org.apache.pekko.actor.typed.scaladsl.Behaviors

import scala.concurrent.duration.*

/** `df` という名前で動かす、DF（イエローページ）のエージェントです。登録と解除と検索に答えます。 */
private[pekko] object DirectoryFacilitator {
  val localName: LocalName = LocalName("df")

  /** @param limit 1 回の検索で返す件数の上限です */
  def agent(store: DfStore, limit: Int): PekkoAgent =
    PekkoAgent(context => {
      val behavior =
        Behaviors.withTimers[AclMessage](timers => {
          def serve(state: DfState): Behavior[AclMessage] =
            Behaviors.receiveMessage[AclMessage](message => {
              val outcome = store.answer(state, context.id, message, limit)
              outcome.replies.foreach(context.send)
              outcome.waiting.foreach((conversation, wait) => {
                timers.startSingleTimer(
                  conversation,
                  AclMessage(Performative.Failure)
                    .copy(
                      conversationId = ConversationId(conversation),
                      inReplyTo = DfAnswers.TimedOut
                    ),
                  wait.toMillis.millis
                )
              })
              serve(outcome.state)
            })
          serve(store.initial)
        })
      // 依頼 1 件の例外で DF が止まらないように、状態を残して続けます
      Behaviors.supervise(behavior).onFailure(SupervisorStrategy.resume)
    })
}
