package io.github.kijuky.jade.common

import io.github.kijuky.jade.common.model.ClassName

import java.time.Duration

/** FrontEnd として BackEnd につなぐときの設定です。
  *
  * @param retry 切れた接続を、つなぎ直す間隔です。JADE の `reconnection-retry-time` です
  * @param maxDisconnection つなぎ直せないまま、これを過ぎると終了します。JADE の `max-disconnection-time` です
  * @param keepAlive 送るものが無いときに、接続を確かめる間隔です。JADE の `keep-alive-time` です
  * @param mediatorClass JADE に作らせる BackEnd のクラスです。JADE の `BEManagementService` につなぐときは
  *   `jade.imtp.leap.nio.NIOBEDispatcher` にします
  */
final case class FrontEndOptions(
    retry: Duration,
    maxDisconnection: Duration,
    keepAlive: Duration,
    mediatorClass: ClassName
)

object FrontEndOptions {

  /** JADE のデフォルトと同じです。 */
  val default: FrontEndOptions =
    FrontEndOptions(
      Duration.ofSeconds(10),
      Duration.ofMinutes(10),
      Duration.ofMinutes(1),
      ClassName("jade.imtp.leap.JICP.BIBEDispatcher")
    )
}
