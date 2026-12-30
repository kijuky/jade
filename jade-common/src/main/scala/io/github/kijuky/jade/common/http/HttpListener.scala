package io.github.kijuky.jade.common.http

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsParameters
import com.sun.net.httpserver.HttpsServer
import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Security

import java.net.InetSocketAddress
import java.util.concurrent.Executors
import javax.net.ssl.SSLContext

/** JDK の HTTP サーバーで待ち受けます。`SSLContext` で HTTPS にできます。リクエストは仮想スレッドで受けます。 */
private[jade] object HttpListener {

  /** 受け付けを待たせておける接続の数です。超えた接続は OS が捨て、相手は 1 秒から数秒後につなぎ直します。 */
  private val Backlog = 1024
  private val MaxBodyBytes = 10 * 1024 * 1024

  /** `path` へのリクエストを `handle` に渡します。
    *
    * @param tls HTTPS にするときの証明書です
    */
  def open(
      at: Endpoint,
      path: String,
      tls: Option[SSLContext],
      security: Security
  )(handle: HttpExchange => Unit): HttpServer = {
    val address = InetSocketAddress(at.host.value, at.port.number)
    val server =
      tls.fold(HttpServer.create(address, Backlog))(context => {
        val secured = HttpsServer.create(address, Backlog)
        secured.setHttpsConfigurator(configurator(context, security))
        secured
      })
    server.createContext(path, handle(_))
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor())
    server.start()
    server
  }

  private def configurator(
      context: SSLContext,
      security: Security
  ): HttpsConfigurator =
    new HttpsConfigurator(context) {
      override def configure(parameters: HttpsParameters): Unit = {
        val engine = security.engine(context, false)
        parameters.setSSLParameters(engine.getSSLParameters)
      }
    }

  /** 本体です。大きすぎれば `None` です。 */
  def body(exchange: HttpExchange): Option[Array[Byte]] =
    Some(exchange.getRequestBody.readNBytes(MaxBodyBytes + 1))
      .filter(_.length <= MaxBodyBytes)
}
