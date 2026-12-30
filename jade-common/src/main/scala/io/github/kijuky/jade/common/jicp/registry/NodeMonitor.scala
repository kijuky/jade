// Written with reference to JADE 4.6.0. Notice added on 2026-12-29.
// Copyright (C) 2000 CSELT S.p.A. and Telecom Italia S.p.A. (JADE), 2026 kijuky. LGPL 2.1.

package io.github.kijuky.jade.common.jicp.registry

import io.github.kijuky.jade.common.jicp.codec.JicpLink
import io.github.kijuky.jade.common.jicp.member.LocalNode
import io.github.kijuky.jade.common.jicp.protocol.Command
import io.github.kijuky.jade.common.jicp.protocol.NodeCommand
import io.github.kijuky.jade.common.jicp.protocol.NodeRef
import io.github.kijuky.jade.common.jicp.protocol.Value
import io.github.kijuky.jade.common.model.ContainerName
import io.github.kijuky.jade.common.runtime.Engine

import java.util.concurrent.ConcurrentHashMap
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** 参加したコンテナーの生存を確かめ、応答しなくなったら一覧から外します。
  *
  * JADE の BlockingNodeFailureMonitor と同じく、相手が終了するまで応答の来ない生存確認を送って待ちます。接続が切れたら、
  * すぐに応答の来る生存確認で、もう一度確かめます。
  *
  * @param interval 待っている間、すぐに応答の来る生存確認も、この間隔で送ります。接続が切れたことが伝わらないまま居なくなった相手に、これで気づきます
  */
private[jade] final class NodeMonitor(
    registry: ContainerRegistry,
    transport: JicpLink,
    node: LocalNode,
    interval: FiniteDuration
)(using engine: Engine) {
  private given ExecutionContext = engine.executionContext

  // コンテナーごとの、待っている生存確認の接続を閉じる口です
  private val waiting = ConcurrentHashMap[ContainerName, Promise[Unit]]()

  /** 相手が終了するか、つながらなくなるまで、生存を確かめます。同じ名前のコンテナーが参加し直していれば、前の相手はもう確かめません。 */
  def watch(name: ContainerName): Unit =
    registry.read(_.containers.get(name)).foreach(_.foreach(watch(name, _)))

  /** 待っている生存確認の接続を閉じます。 */
  def close(): Unit =
    waiting.values.asScala.foreach(_.trySuccess(()))

  private def watch(name: ContainerName, found: NodeRef): Unit = {
    val stop = Promise[Unit]()
    Option(waiting.put(name, stop)).foreach(_.trySuccess(()))
    // 閉じるのと同時に始めたなら、こちらで止めます
    if (node.exited) stop.trySuccess(())
    interrupt(name, found, stop)
    transport
      .holdAll(found, ping(found, NodeCommand.PingBlocking), stop.future)
      .map(lives)
      .recoverWith(_ => confirm(found))
      .foreach(alive => {
        stop.trySuccess(())
        // こちらを閉じた後は、相手を外しません。残した一覧から消えてしまいます
        if (waiting.remove(name, stop) && !node.exited) {
          if (alive) watch(name) else registry.remove(name)
        }
      })
  }

  // 待っている間に、応答しなくなるか、一覧から外れていたら、待つのをやめます
  private def interrupt(
      name: ContainerName,
      found: NodeRef,
      stop: Promise[Unit]
  ): Unit =
    engine
      .after(interval)(registry.read(_.containers.contains(name)))
      .flatMap(listed => {
        if (listed && !stop.isCompleted) reachable(found)
        else Future.successful(false)
      })
      .foreach(alive => {
        if (alive) interrupt(name, found, stop) else stop.trySuccess(())
      })

  // 接続だけが切れていたなら、少し置いて待ち直します
  private def confirm(found: NodeRef): Future[Boolean] =
    reachable(found).flatMap(alive => {
      if (alive) engine.after(1.second)(Future.successful(true))
      else Future.successful(false)
    })

  private def reachable(found: NodeRef): Future[Boolean] =
    transport
      .callAll(found, ping(found, NodeCommand.PingNonBlocking))
      .map(lives)
      .recover(_ => false)

  private def ping(found: NodeRef, command: NodeCommand): Command =
    Command(
      command.code,
      found.id,
      Seq(Value.Flag(command == NodeCommand.PingBlocking))
    )

  // 終了するところなら true が返ります
  private def lives(answers: Seq[Command]): Boolean =
    answers.forall(_.params != Seq(Value.Flag(true)))
}
