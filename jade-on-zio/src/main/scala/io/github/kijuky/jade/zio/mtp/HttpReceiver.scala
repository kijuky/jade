package io.github.kijuky.jade.zio.mtp

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.http.HttpMessage
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.TransportAddress
import zio.Scope
import zio.UIO
import zio.ZEnvironment
import zio.ZIO
import zio.http.Handler
import zio.http.Header
import zio.http.Method
import zio.http.Request
import zio.http.Response
import zio.http.Routes
import zio.http.Server
import zio.http.Status

/** HTTP の MTP（FIPA SC00084）の受け口です。`/acc` に届いた要求から、メッセージを取り出します。 */
private[zio] object HttpReceiver {
  private val MaxBodyBytes = 10 * 1024 * 1024

  /** 受け付けを始めます。`Scope` を閉じると、受け付けをやめます。
    *
    * @param onMessage 届いたメッセージと、封筒の宛先
    * @return ほかのプラットフォームがメッセージを送ってくる URL
    */
  def bind(
      at: Endpoint,
      onMessage: (AclMessage, Seq[AgentId]) => UIO[Unit]
  ): ZIO[Scope, Throwable, TransportAddress] =
    for {
      environment <-
        Server
          .defaultWith(
            _.binding(at.host.value, at.port.number)
              .disableRequestStreaming(MaxBodyBytes)
          )
          .build
      server = environment.get[Server]
      // 受け口は環境を使いません。呼び出し側の Scope を渡すと、zio-http が環境を絞るときに失敗します
      _ <-
        server
          .install(routes(onMessage))
          .provideEnvironment(ZEnvironment.empty)
      port <- server.port
    } yield TransportAddress(s"http://${at.host.value}:$port/acc")

  private def routes(
      onMessage: (AclMessage, Seq[AgentId]) => UIO[Unit]
  ): Routes[Any, Response] =
    Routes(
      Method.POST / "acc" -> Handler.fromFunctionZIO[Request](request => {
        receive(request, onMessage)
      })
    )

  private def receive(
      request: Request,
      onMessage: (AclMessage, Seq[AgentId]) => UIO[Unit]
  ): UIO[Response] =
    request.body.asArray
      .mapError(_.toString)
      .flatMap(body => {
        val kind = request.rawHeader(Header.ContentType.name)
        ZIO.fromEither(HttpMessage.decode(kind, body))
      })
      .foldZIO(
        error => {
          ZIO
            .logWarning(s"rejected a message: $error")
            .as(Response.status(Status.BadRequest))
        },
        (message, to) => onMessage(message, to).as(Response.ok)
      )
}
