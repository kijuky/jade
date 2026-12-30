package io.github.kijuky.jade.common

import io.github.kijuky.jade.common.model.ClassName

import java.time.Duration

/** FrontEnd として BackEnd につなぐときの設定です。
  *
  * @param retry 切れた接続を、つなぎ直す間隔です。JADE の `reconnection-retry-time` です
  * @param maxDisconnection つなぎ直せないまま、これを過ぎると終了します。JADE の `max-disconnection-time` です
  * @param keepAlive 送るものが無いときに、接続を確かめる間隔です。JADE の `keep-alive-time` です
  * @param dropDown 何もやりとりしないまま、これを過ぎると、接続を閉じて休みます。`None` なら休みません。JADE の `drop-down-time`
  *   です。休んでいる間に届いたメッセージは、次に何かを送ってつなぎ直すまで、BackEnd に溜まります。溜まり始めてから `maxDisconnection`
  *   を過ぎると、BackEnd は無くなります
  * @param mediatorClass JADE に作らせる BackEnd のクラスです。JADE の `BEManagementService` につなぐときは
  *   `jade.imtp.leap.nio.NIOBEDispatcher` にします
  */
final case class FrontEndOptions(
    retry: Duration,
    maxDisconnection: Duration,
    keepAlive: Duration,
    dropDown: Option[Duration],
    mediatorClass: ClassName
)

object FrontEndOptions {

  /** JADE のデフォルトと同じです。 */
  val default: FrontEndOptions =
    FrontEndOptions(
      Duration.ofSeconds(10),
      Duration.ofMinutes(10),
      Duration.ofMinutes(1),
      None,
      ClassName("jade.imtp.leap.JICP.BIBEDispatcher")
    )
}
