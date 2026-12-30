package io.github.kijuky.jade.common.jicp.frontend.http

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.common.http.HttpListener
import io.github.kijuky.jade.common.jicp.codec.JicpPacket
import io.github.kijuky.jade.common.jicp.codec.PacketType
import io.github.kijuky.jade.common.jicp.frontend.FrontEndReplies
import io.github.kijuky.jade.common.jicp.frontend.FrontEndSessions
import io.github.kijuky.jade.common.model.MediatorId
import io.github.kijuky.jade.common.runtime.Engine
import scodec.bits.BitVector
import scodec.bits.ByteVector

import java.net.InetAddress
import scala.util.Failure
import scala.util.Success
import scala.util.Try

/** 分割コンテナーの FrontEnd を、HTTP か HTTPS で受け付けます。 */
private[jade] final class HttpFrontEndServer private (
    server: HttpServer,
    sessions: FrontEndSessions
) extends AutoCloseable {

  val port: Port = Port(server.getAddress.getPort)

  override def close(): Unit = {
    sessions.endAll()
    server.stop(0)
  }
}

private[jade] object HttpFrontEndServer {
  private val Path = "/jade"

  // 理由は本体に書かず、ログにだけ出力します
  private val Forbidden = 403
  private val BadRequest = 400

  /** FrontEnd は、これを受け取ると、つなぎ直しに来ます。 */
  private val Gone = 410

  /** 待ち受けを始めます。自分のマシンの外からも接続できるアドレスでは、`security.containers` の証明書が要ります。 */
  def open(at: Endpoint, security: Security, sessions: FrontEndSessions)(using
      engine: Engine
  ): HttpFrontEndServer = {
    val local = InetAddress.getByName(at.host.value).isLoopbackAddress
    require(
      local || security.containers.isDefined,
      "front ends over plain HTTP are accepted only on this machine, " +
        s"not on ${at.host.value}; set security.containers to use HTTPS"
    )
    val exchanges = HttpExchanges(FrontEndReplies(at.host, sessions))
    val server =
      HttpListener.open(at, Path, security.containers, security)(
        handle(exchanges, _)
      )
    HttpFrontEndServer(server, sessions)
  }

  private def handle(exchanges: HttpExchanges, exchange: HttpExchange)(using
      engine: Engine
  ): Unit = {
    // ほかのサイトを開いたブラウザーからも、自分のマシンには届きます。ブラウザーの POST には、必ず Origin が付きます
    if (exchange.getRequestHeaders.containsKey("Origin"))
      exchange.sendResponseHeaders(Forbidden, -1)
    else
      Try(packet(exchange).map(exchanges.answer)) match {
        case Success(Some(Some(answer))) =>
          val body = answer.encode.toArray
          exchange.sendResponseHeaders(200, body.length)
          exchange.getResponseBody.write(body)
        case Success(Some(None)) => exchange.sendResponseHeaders(Gone, -1)
        case Success(None)       =>
          exchange.sendResponseHeaders(BadRequest, -1)
        case Failure(error) =>
          engine.warn(s"rejected a front end request: $error")
          exchange.sendResponseHeaders(BadRequest, -1)
      }
    exchange.close()
  }

  // JADE の MIDP の FrontEnd は、つなぎ直しを GET で頼みます
  private def packet(exchange: HttpExchange): Option[JicpPacket] =
    exchange.getRequestMethod match {
      case "GET" =>
        Option(exchange.getRequestHeaders.getFirst("recipient-id")).map(id => {
          JicpPacket(
            PacketType.ConnectMediator,
            0,
            Array.emptyByteArray,
            None,
            Some(MediatorId(id))
          )
        })
      case "POST" =>
        HttpListener.body(exchange).flatMap(body => {
          JicpPacket.feed(
            BitVector.empty,
            ByteVector.view(body)
          ).last.headOption
        })
      case _ => None
    }
}
