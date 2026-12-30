package io.github.kijuky.jade.common.jicp.codec

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.jicp.protocol.Command
import io.github.kijuky.jade.common.jicp.protocol.NodeRef

import scala.concurrent.ExecutionContext
import scala.concurrent.Future

/** JICP でコマンドを送受信するリンクです。TCP の扱いは、実行環境ごとに書きます。 */
private[jade] trait JicpLink {

  /** コマンドを受け付けているアドレスです。 */
  def address: Endpoint

  /** コマンドを送ります。応答が届くと完了します。しばらく応答が無ければ失敗します。 */
  def call(to: Endpoint, command: Command): Future[Command]

  /** 相手が終了するまで応答の来ないコマンドを送ります。応答を待つ時間に、制限はありません。
    *
    * @param stop 完了すると、待つのをやめて接続を閉じ、失敗します
    */
  def hold(
      to: Endpoint,
      command: Command,
      stop: Future[Unit]
  ): Future[Command]

  /** ノードのすべての宛先にコマンドを送ります。 */
  def callAll(node: NodeRef, command: Command): Future[Seq[Command]] =
    Future.traverse(node.addresses)(call(_, command))(using
      summon,
      ExecutionContext.parasitic
    )

  /** ノードのすべての宛先に、[[hold]] で送ります。 */
  def holdAll(
      node: NodeRef,
      command: Command,
      stop: Future[Unit]
  ): Future[Seq[Command]] =
    Future.traverse(node.addresses)(hold(_, command, stop))(using
      summon,
      ExecutionContext.parasitic
    )

  /** 受け付けをやめ、開いている接続を切ります。 */
  def close(): Future[Unit]
}

private[jade] object JicpLink {

  /** 受け取ったコマンドのハンドラーです。時間がかかってもかまいません。 */
  type Handler = Command => Future[Command]

  /** `handler` でコマンドを処理するサーバーを作ります。 */
  type Bind = Handler => Future[JicpLink]
}
