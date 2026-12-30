package io.github.kijuky.jade.zio.mtp

import com.sun.net.httpserver.HttpExchange
import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.common.http.HttpListener
import io.github.kijuky.jade.common.http.HttpMessage
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.TransportAddress
import zio.Scope
import zio.UIO
import zio.Unsafe
import zio.ZIO

/** HTTP の MTP（FIPA SC00084）のエンドポイントです。`/acc` に届いたリクエストから、メッセージを取り出します。
  *
  * `SSLContext` で HTTPS にできるように、JDK の HTTP サーバーを使います。リクエストは仮想スレッドで受け、ZIO で配ります。
  */
private[zio] object HttpReceiver {

  /** 受け付けを始めます。`security.mtp` があれば HTTPS です。`Scope` を閉じると、受け付けをやめます。
    *
    * @param onMessage 届いたメッセージと、エンベロープの宛先
    * @return ほかのプラットフォームがメッセージを送ってくる URL
    */
  def bind(
      at: Endpoint,
      security: Security,
      onMessage: (AclMessage, Seq[AgentId]) => UIO[Unit]
  ): ZIO[Scope, Throwable, TransportAddress] =
    for {
      runtime <- ZIO.runtime[Any]
      server <-
        ZIO.acquireRelease(
          ZIO.attemptBlocking(
            HttpListener.open(at, "/acc", security.mtp, security)(exchange => {
              Unsafe.unsafely(
                runtime.unsafe.run(receive(exchange, onMessage))
              )
              ()
            })
          )
        )(server => ZIO.attemptBlocking(server.stop(0)).ignore)
      scheme = if (security.mtp.isDefined) "https" else "http"
      port = server.getAddress.getPort
    } yield TransportAddress(s"$scheme://${at.host.value}:$port/acc")

  private def receive(
      exchange: HttpExchange,
      onMessage: (AclMessage, Seq[AgentId]) => UIO[Unit]
  ): UIO[Unit] =
    read(exchange)
      .flatMap(body => {
        val kind = Option(exchange.getRequestHeaders.getFirst("Content-Type"))
        ZIO.fromEither(HttpMessage.decode(kind, body))
      })
      .foldZIO(
        error => {
          ZIO.logWarning(s"rejected a message: $error").as(400)
        },
        (message, to) => onMessage(message, to).as(200)
      )
      .flatMap(status => answer(exchange, status))

  private def read(exchange: HttpExchange): ZIO[Any, String, Array[Byte]] =
    if (exchange.getRequestMethod != "POST") ZIO.fail("expected POST")
    else {
      ZIO
        .attemptBlocking(HttpListener.body(exchange))
        .mapError(_.toString)
        .someOrFail("the message is too large")
    }

  private def answer(exchange: HttpExchange, status: Int): UIO[Unit] =
    ZIO
      .attemptBlocking({
        exchange.sendResponseHeaders(status, -1)
        exchange.close()
      })
      .ignore
}
