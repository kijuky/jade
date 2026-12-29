package io.github.kijuky.jade.pekko.ams.observation

import io.github.kijuky.jade.common.Host
import io.github.kijuky.jade.common.acl.Expression
import io.github.kijuky.jade.common.local.Observation
import io.github.kijuky.jade.common.local.PlatformEvent
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.AgentName
import io.github.kijuky.jade.common.model.ContainerName
import io.github.kijuky.jade.common.model.ConversationId
import io.github.kijuky.jade.common.model.Performative
import io.github.kijuky.jade.common.model.PlatformName
import io.github.kijuky.jade.pekko.assembly.Scope
import org.apache.pekko.actor.typed.Behavior
import org.apache.pekko.actor.typed.scaladsl.Behaviors

import scala.collection.immutable.VectorMap

/** JADE の監視の道具（オントロジー JADE-Introspection）の購読を受けて、出来事を知らせます。
  *
  * 1 つの actor で順に処理するので、購読を始めたときの姿と、その後の出来事は、起きた順に届きます。
  */
private[pekko] final class Introspection(
    platform: PlatformName,
    host: Host,
    send: AclMessage => Unit,
    scope: Scope
) {
  private val actor =
    scope.spawn(
      behavior(
        PlatformView(
          platform,
          host,
          Seq(ContainerName.Main),
          VectorMap.empty,
          Nil
        ),
        Map.empty,
        Observations(platform, Map.empty)
      ),
      "introspection"
    )

  def publish(event: PlatformEvent): Unit = {
    actor ! Introspection.Input.Publish(event)
  }

  /** @param envelope 知らせに使う、中身の無いメッセージです
    * @param description プラットフォームの説明（ap-description）です
    */
  def subscribe(
      tool: AgentId,
      envelope: AclMessage,
      description: Expression
  ): Unit = {
    actor ! Introspection.Input.Subscribe(tool, envelope, description)
  }

  def cancel(tool: AgentId): Unit = {
    actor ! Introspection.Input.Cancel(tool)
  }

  /** このコンテナーのエージェントの観測を、始めるか終えます。 */
  def observe(
      kind: Observation,
      tool: AgentId,
      target: AgentId,
      on: Boolean
  ): Unit = {
    actor ! Introspection.Input.Observe(kind, tool, target, on)
  }

  private def behavior(
      view: PlatformView,
      tools: Map[String, AclMessage],
      observations: Observations
  ): Behavior[Introspection.Input] =
    Behaviors.receiveMessage[Introspection.Input]({
      case Introspection.Input.Publish(event) =>
        val (next, news) = view.apply(event)
        // 止まった道具には、もう知らせません
        val left =
          event match {
            case PlatformEvent.AgentDead(localName) =>
              tools.removed(AgentName.key(localName))
            case _ => tools
          }
        left.values.foreach(tell(_, news))
        val (reacted, told) = observations.react(event)
        told.foreach(notify)
        behavior(next, left, reacted)
      case Introspection.Input.Subscribe(tool, envelope, description) =>
        tell(envelope, view.snapshot(description))
        val key = AgentName.key(tool.localName)
        behavior(view, tools.updated(key, envelope), observations)
      case Introspection.Input.Cancel(tool) =>
        val left = tools.removed(AgentName.key(tool.localName))
        behavior(view, left, observations)
      case Introspection.Input.Observe(kind, tool, target, true) =>
        val (next, started) = observations.start(kind, tool, target, notifier)
        notify(started)
        behavior(view, tools, next)
      case Introspection.Input.Observe(kind, tool, target, false) =>
        behavior(view, tools, observations.stop(kind, tool, target))
    })

  private def notifier: AgentId =
    AgentId(s"${AgentName.Ams}@$platform")

  private def notify(news: Observations.News): Unit = {
    val message =
      AclMessage(
        Performative.Inform,
        Seq(news.tool),
        Expression.Group(Seq(news.content)).render
      )
    send(
      message.copy(
        sender = Some(notifier),
        language = "fipa-sl0",
        ontology = Introspection.Ontology,
        conversationId =
          ConversationId(s"${news.tool.name}${news.conversation}")
      )
    )
  }

  private def tell(envelope: AclMessage, news: Seq[Expression]): Unit = {
    news.foreach(record => {
      // SL の述語の引数は、名前を付けずに並べます
      val occurred = Expression.list("occurred", Seq(record))
      send(envelope.copy(content = Expression.Group(Seq(occurred)).render))
    })
  }
}

private[pekko] object Introspection {
  val Ontology = "JADE-Introspection"

  private enum Input {
    case Publish(event: PlatformEvent)
    case Subscribe(
        tool: AgentId,
        envelope: AclMessage,
        description: Expression
    )
    case Cancel(tool: AgentId)
    case Observe(
        kind: Observation,
        tool: AgentId,
        target: AgentId,
        on: Boolean
    )
  }
}
