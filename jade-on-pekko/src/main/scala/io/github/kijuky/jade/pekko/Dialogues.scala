package io.github.kijuky.jade.pekko

import io.github.kijuky.jade.common.dialogue.Dialogue
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.pekko.local.Conversing
import org.apache.pekko.actor.typed.Behavior
import org.apache.pekko.actor.typed.scaladsl.Behaviors

import java.time.Clock
import scala.concurrent.Future

/** [[io.github.kijuky.jade.common.dialogue.Dialogue]] を動かすエージェントです。 */
object Dialogues {

  /** `dialogues` を並行に動かします。全部が終わると、エージェントも終わります。[[PekkoAgent]] に渡す関数の中で使います。
    *
    * どの対話も待っていないメッセージは、後で待つかもしれないので、届いた順に取っておきます。
    * 対話が失敗すると、エージェントも失敗します。`Dialogue.fork` で始めたものの失敗は、ログに残すだけです。
    */
  def run(agent: AgentContext)(
      dialogues: Dialogue[Future, Any]*
  )(using clock: Clock): Behavior[AclMessage] =
    Behaviors
      .setup[AclMessage | Conversing.Wake](actor => {
        Conversing(agent, actor, clock).start(dialogues)
      })
      .narrow[AclMessage]
}
