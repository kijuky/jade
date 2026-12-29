package io.github.kijuky.jade.common.jicp.codec

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.jicp.protocol.Command
import io.github.kijuky.jade.common.jicp.protocol.NodeRef

import scala.concurrent.ExecutionContext
import scala.concurrent.Future

/** JICP で命令を送り、受け付けている口です。TCP の扱いは、実行環境ごとに書きます。 */
private[jade] trait JicpLink {

  /** 命令を受け付けているアドレスです。 */
  def address: Endpoint

  /** 命令を送ります。応答が届くと完了します。 */
  def call(to: Endpoint, command: Command): Future[Command]

  /** ノードのすべての宛先に命令を送ります。 */
  def callAll(node: NodeRef, command: Command): Future[Seq[Command]] =
    Future.traverse(node.addresses)(call(_, command))(using
      summon,
      ExecutionContext.parasitic
    )

  /** 受け付けをやめ、開いている接続を切ります。 */
  def close(): Future[Unit]
}

private[jade] object JicpLink {

  /** 受け取った命令に答える口です。時間がかかってもかまいません。 */
  type Handler = Command => Future[Command]

  /** `handler` で命令を受け付ける口を作ります。 */
  type Bind = Handler => Future[JicpLink]
}
