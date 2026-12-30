package io.github.kijuky.jade.pekko

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.MessageTemplate
import io.github.kijuky.jade.common.model.Performative
import org.apache.pekko.actor.Cancellable
import org.apache.pekko.actor.typed.Behavior
import org.apache.pekko.actor.typed.scaladsl.Behaviors

import java.util.Collections
import java.util.IdentityHashMap
import scala.collection.mutable
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*

/** 条件に合うメッセージだけを先に受け取るための、エージェントの受信箱です。JADE の `receive(MessageTemplate)` にあたります。
  *
  * [[Inbox.open]] で作ります。合わないメッセージは届いた順に取っておき、後の `receive` で渡します。
  * エージェントは、いつも `receive` の返す `Behavior` で待つようにしてください。1 つのエージェントの中だけで使います。
  */
final class Inbox private (
    waiting: mutable.ArrayDeque[AclMessage],
    // 止めるのが間に合わず、後から届く時間切れの合図です
    late: mutable.Set[AclMessage]
) {

  /** `template` に合う最初のメッセージを `next` に渡します。無ければ、届くまで待ちます。 */
  def receive(template: MessageTemplate)(
      next: AclMessage => Behavior[AclMessage]
  ): Behavior[AclMessage] =
    Behaviors.setup(_ => {
      poll(template).fold(waitFor(template, next))(next)
    })

  /** `within` のあいだに届かなければ、`None` を渡します。 */
  def receive(template: MessageTemplate, within: FiniteDuration)(
      next: Option[AclMessage] => Behavior[AclMessage]
  ): Behavior[AclMessage] =
    Behaviors.setup(context => {
      poll(template)
        .map(found => next(Some(found)))
        .getOrElse({
          val alarm = AclMessage(Performative.Inform)
          val timer = context.scheduleOnce(within, context.self, alarm)
          waitUntil(template, alarm, timer, next)
        })
    })

  /** 待たずに取り出します。合うメッセージが無ければ `None` です。 */
  def poll(template: MessageTemplate): Option[AclMessage] =
    waiting.removeFirst(template.matches)

  /** まだ取り出していないメッセージの数です。 */
  def size: Int =
    waiting.size

  private def waitFor(
      template: MessageTemplate,
      next: AclMessage => Behavior[AclMessage]
  ): Behavior[AclMessage] =
    Behaviors.receiveMessage(message => {
      if (late.remove(message)) Behaviors.same
      else if (template.matches(message)) next(message)
      else keep(message)
    })

  private def waitUntil(
      template: MessageTemplate,
      alarm: AclMessage,
      timer: Cancellable,
      next: Option[AclMessage] => Behavior[AclMessage]
  ): Behavior[AclMessage] =
    Behaviors.receiveMessage(message => {
      if (message eq alarm) next(None)
      else if (late.remove(message)) Behaviors.same
      else if (template.matches(message)) {
        if (!timer.cancel()) late.add(alarm)
        next(Some(message))
      } else keep(message)
    })

  private def keep(message: AclMessage): Behavior[AclMessage] = {
    waiting.append(message)
    Behaviors.same
  }
}

object Inbox {

  /** 受信箱を使うエージェントの `Behavior` を作ります。[[PekkoAgent]] に渡す関数の中で使います。 */
  def open(agent: Inbox => Behavior[AclMessage]): Behavior[AclMessage] =
    Behaviors.setup(_ => {
      agent(
        Inbox(
          mutable.ArrayDeque.empty,
          Collections.newSetFromMap(IdentityHashMap()).asScala
        )
      )
    })
}
