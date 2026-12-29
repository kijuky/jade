package io.github.kijuky.jade.pekko.ams

import io.github.kijuky.jade.common.local.PlatformEvent
import io.github.kijuky.jade.common.model.AgentName
import io.github.kijuky.jade.common.model.ClassName
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.pekko.PekkoAgentProvider

import scala.collection.concurrent.TrieMap

/** create-agent で作った Pekko のエージェントの、クラス名と引数です。
  *
  * Pekko のエージェントを移すか増やすときは、同じクラスと引数で作り直します。中の状態は引き継ぎません。
  */
private[pekko] final class Origins(loader: ClassLoader) {
  private val known = TrieMap.empty[String, Origins.Origin]

  /** Pekko のエージェントのクラスでなければ覚えません。JADE のエージェントは、JADE が移します。 */
  def record(
      localName: LocalName,
      className: ClassName,
      arguments: Seq[String]
  ): Unit = {
    if (PekkoAgentProvider.find(className, loader).nonEmpty) {
      val origin = Origins.Origin(className, arguments)
      known.put(AgentName.key(localName), origin)
    }
    ()
  }

  def get(localName: LocalName): Option[Origins.Origin] =
    known.get(AgentName.key(localName))

  def observe(event: PlatformEvent): Unit =
    event match {
      case PlatformEvent.AgentDead(localName) =>
        known.remove(AgentName.key(localName))
        ()
      case _ => ()
    }
}

private[pekko] object Origins {
  final case class Origin(className: ClassName, arguments: Seq[String])
}
