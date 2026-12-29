package io.github.kijuky.jade.zio.delivery

import zio.Queue
import zio.Ref
import zio.Scope
import zio.UIO
import zio.ZIO

/** 宛先ごとの送信の列です。同じ相手への送信は、順番を保ちます。相手が違えば、同時に送ります。
  *
  * 列を処理するファイバーは `scope` に結び、`scope` を閉じると止まります。
  */
private[zio] final class Outboxes private (
    queues: Ref.Synchronized[Map[String, Queue[UIO[Unit]]]],
    scope: Scope
) {

  /** `key` の列の後ろに `task` を足します。 */
  def execute(key: String, task: UIO[Unit]): UIO[Unit] =
    queues
      .modifyZIO(all => {
        all
          .get(key)
          .fold(open.map(queue => (queue, all.updated(key, queue))))(queue => {
            ZIO.succeed((queue, all))
          })
      })
      .flatMap(_.offer(task))
      .unit

  private def open: UIO[Queue[UIO[Unit]]] =
    Queue
      .unbounded[UIO[Unit]]
      .tap(queue => queue.take.flatten.forever.forkIn(scope))
}

private[zio] object Outboxes {

  def make(scope: Scope): UIO[Outboxes] =
    Ref.Synchronized
      .make(Map.empty[String, Queue[UIO[Unit]]])
      .map(queues => Outboxes(queues, scope))
}
