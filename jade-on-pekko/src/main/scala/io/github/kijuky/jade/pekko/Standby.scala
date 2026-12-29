package io.github.kijuky.jade.pekko

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Host
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.common.jicp.replication.Snapshot
import io.github.kijuky.jade.pekko.assembly.Scopes
import io.github.kijuky.jade.pekko.jicp.replication.Follower

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.util.Failure

/** 予備のメインコンテナーです。[[PekkoPlatform.standby]] で作ります。
  *
  * @param takenOver メインコンテナーを引き継ぐと、そのコンテナーで完了します
  */
final class Standby private (
    val takenOver: Future[PekkoPlatform],
    leave: () => Unit
) extends AutoCloseable {

  /** 見張りをやめます。引き継いだ後のコンテナーは、閉じません。 */
  override def close(): Unit = {
    // 引き継いだ後の予備のノードは、そのコンテナーを閉じるときに終了します
    if (!takenOver.isCompleted) {
      leave()
    }
  }
}

private[pekko] object Standby {

  def watch(
      scopes: Scopes,
      leader: Endpoint,
      host: Host,
      security: Security
  )(
      promote: Snapshot => Future[PekkoPlatform]
  ): Future[Standby] = {
    val scope = scopes.open("jade-standby")
    Follower
      .watch(leader, host, security)(using scope)
      .map(watching => {
        def leave(): Unit = {
          watching
            .leave()
            .onComplete(_ => scope.close())(using
              ExecutionContext.parasitic
            )
        }
        val takenOver =
          watching.lost.flatMap(promote)(using ExecutionContext.parasitic)
        takenOver.foreach(platform => {
          platform.whenClosed.foreach(_ => leave())(using
            ExecutionContext.parasitic
          )
        })(using ExecutionContext.parasitic)
        Standby(takenOver, () => leave())
      })(using ExecutionContext.parasitic)
      // 見張り始められなければ、起動したものを残しません
      .andThen({ case Failure(_) => scope.close() })(using
        ExecutionContext.parasitic
      )
  }
}
