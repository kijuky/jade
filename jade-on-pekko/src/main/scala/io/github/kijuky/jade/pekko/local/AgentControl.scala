package io.github.kijuky.jade.pekko.local

import io.github.kijuky.jade.common.model.ClassName
import io.github.kijuky.jade.common.model.LocalName

import scala.concurrent.ExecutionContext
import scala.concurrent.Future

/** ほかのコンテナーからの管理の命令を、このコンテナーのエージェントに反映する口です。対象が居なければ false を返します。 */
private[pekko] trait AgentControl {
  def kill(localName: LocalName): Future[Boolean]

  /** メッセージを配るのを止めます。届いたメッセージは、再開まで取っておきます。 */
  def suspend(localName: LocalName): Future[Boolean]

  def resume(localName: LocalName): Future[Boolean]

  /** クラス名で指定されたエージェントを起動します。クラスは [[PekkoAgentProvider]] です。 */
  def create(
      localName: LocalName,
      className: ClassName,
      arguments: Seq[String]
  ): Future[Unit]

  /** このコンテナーを終了します。 */
  def shutdown(): Unit

  /** エージェントの起動を `creator` に任せ、中断と再開を `changed` にも知らせます。 */
  def forwarding(
      creator: AgentControl.Creator,
      changed: (String, Boolean) => Unit
  ): AgentControl = {
    val original = this
    given ExecutionContext = ExecutionContext.parasitic
    new AgentControl {
      export original.{create as _, suspend as _, resume as _, *}

      override def create(
          localName: LocalName,
          className: ClassName,
          arguments: Seq[String]
      ): Future[Unit] =
        creator(localName, className, arguments)

      override def suspend(localName: LocalName): Future[Boolean] =
        report(original.suspend(localName), localName, true)

      override def resume(localName: LocalName): Future[Boolean] =
        report(original.resume(localName), localName, false)

      private def report(
          done: Future[Boolean],
          localName: LocalName,
          suspended: Boolean
      ): Future[Boolean] =
        done.map(found => {
          if (found) changed(localName, suspended)
          found
        })
    }
  }
}

private[pekko] object AgentControl {

  /** ローカル名、クラス名、引数からエージェントを起動します。 */
  private type Creator = (String, String, Seq[String]) => Future[Unit]
}
