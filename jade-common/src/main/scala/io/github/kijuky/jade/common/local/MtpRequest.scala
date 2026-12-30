package io.github.kijuky.jade.common.local

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Host
import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.model.ClassName
import io.github.kijuky.jade.common.model.TransportAddress

/** AMS への install-mtp で指定される、クラスの名前とアドレスです。 */
private[jade] object MtpRequest {

  /** JADE の HTTP の MTP です。JADE の管理画面から頼めるように、この名前は組み込みの MTP として扱います。 */
  val Http: ClassName = ClassName("jade.mtp.http.MessageTransportProtocol")

  /** JADE の IIOP の MTP です。`jade-on-pekko-iiop` か `jade-on-zio-iiop` があれば、それを使います。 */
  val Iiop: ClassName = ClassName("jade.mtp.iiop.MessageTransportProtocol")

  // JADE の HTTP の MTP のデフォルトです
  private val DefaultPort = 7778

  private val Written =
    """(?i)(?:https?://|corbaloc:(?:iiop)?:(?:\d+\.\d+@)?)(\[[^\]]+\]|[^:/\[]+)(?::(\d{1,5}))?(?:/.*)?""".r

  /** 待ち受けるエンドポイントです。空なら、自分のマシンの空いているポートです。
    *
    * @throws IllegalArgumentException 読めないアドレスのときです
    */
  def endpoint(address: TransportAddress): Endpoint =
    address match {
      case ""                  => Endpoint.loopback(Port.Any)
      case Written(host, port) =>
        val number = Option(port).fold(DefaultPort)(_.toInt)
        require(number <= 0xffff, s"no such port: $number")
        Endpoint(Host(host), Port(number))
      case _ =>
        throw IllegalArgumentException(s"cannot listen at $address")
    }
}
