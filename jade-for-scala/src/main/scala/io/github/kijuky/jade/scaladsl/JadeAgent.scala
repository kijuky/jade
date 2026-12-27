package io.github.kijuky.jade.scaladsl

import jade.core.Agent
import jade.domain.DFService

import scala.collection.mutable

/** 定義を実行する JADE のエージェントです。
  *
  * JADE の起動オプションのようにクラス名でエージェントを指定するときは、引数なしのクラスで継承します。
  */
class JadeAgent(definition: ScalaAgent) extends Agent {

  /** DF に登録しているサービスです。 */
  private[scaladsl] val registered = mutable.Buffer.empty[Service]

  final override protected def setup(): Unit = {
    definition.setup(this)
  }

  // override するときは super.takeDown() を呼びます
  override protected def takeDown(): Unit = {
    if (registered.nonEmpty) DFService.deregister(this)
  }
}
