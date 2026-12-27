package io.github.kijuky.jade.scaladsl

import jade.core.Agent
import jade.domain.DFService

import scala.collection.mutable

/** 振る舞いをコンストラクタで渡すエージェントです。
  *
  * `behaviour` は `setup` で実行します。中では `register` や `onMessage` などの関数が使えます。
  * JADE はクラス名からエージェントを作るので、引数なしのクラスで継承します。
  */
abstract class ScalaAgent(behaviour: ScalaAgent ?=> Unit) extends Agent {

  /** DF に登録しているサービスです。 */
  private[scaladsl] val registered = mutable.Buffer.empty[Service]

  final override protected def setup(): Unit = {
    behaviour(using this)
  }

  // override するときは super.takeDown() を呼びます
  override protected def takeDown(): Unit = {
    if (registered.nonEmpty) DFService.deregister(this)
  }
}
