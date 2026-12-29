package io.github.kijuky.jade.pekko.http

import io.github.kijuky.jade.pekko.acl.AclCodec
import io.github.kijuky.jade.pekko.model.AclMessage
import io.github.kijuky.jade.pekko.model.AgentId
import io.github.kijuky.jade.pekko.security.crypto.Sealed
import org.apache.pekko.actor.typed.ActorSystem
import org.apache.pekko.http.scaladsl.model.HttpRequest
import org.apache.pekko.http.scaladsl.model.HttpResponse
import org.apache.pekko.http.scaladsl.model.Multipart
import org.apache.pekko.http.scaladsl.model.StatusCodes
import org.apache.pekko.http.scaladsl.unmarshalling.Unmarshal
import org.apache.pekko.stream.Materializer
import org.apache.pekko.util.ByteString

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.duration.*

/** HTTP で届いた要求から、メッセージを取り出します。 */
private[http] final class HttpReceiver(
    onMessage: (AclMessage, Seq[AgentId]) => Unit,
    onError: String => Unit
)(using system: ActorSystem[?], materializer: Materializer) {
  private given ExecutionContext = system.executionContext

  private val maxBodyBytes = 10L * 1024 * 1024

  def receive(request: HttpRequest): Future[HttpResponse] =
    if (request.uri.path.toString != "/acc") {
      request.discardEntityBytes()
      Future.successful(HttpResponse(StatusCodes.NotFound))
    } else {
      Unmarshal(request.entity.withSizeLimit(maxBodyBytes))
        .to[Multipart.General]
        .flatMap(_.toStrict(30.seconds))
        .map(multipart => decode(multipart.strictParts.map(_.entity.data)))
        .recover(error => Left(error.toString))
        .map(
          _.fold(
            error => {
              onError(s"rejected a message: $error")
              HttpResponse(StatusCodes.BadRequest)
            },
            (message, to) => {
              onMessage(message, to)
              HttpResponse(StatusCodes.OK)
            }
          )
        )
    }

  // 1 つ目の部分が封筒、2 つ目がメッセージです
  private def decode(
      parts: Seq[ByteString]
  ): Either[String, (AclMessage, Seq[AgentId])] =
    parts match {
      case Seq(xml, payload) =>
        for {
          envelope <- Envelope.decode(xml.toArray)
          message <- message(envelope, payload.toArray)
        } yield (message, envelope.to)
      case _ => Left("expected an envelope and a message")
    }

  // 封筒に `X-security` があれば、本文は読まず、配るときに確かめて開きます
  private def message(
      envelope: Envelope,
      payload: Array[Byte]
  ): Either[String, AclMessage] = {
    val charset = envelope.payloadEncoding
    def property(name: String) =
      envelope.properties.collectFirst({ case (`name`, _, value) => value })
    property(Sealed.SecurityProperty).fold(
      AclCodec.decode(String(payload, charset), charset)
    )(security => {
      val certificate =
        property(Sealed.CertificateProperty).getOrElse(Array.emptyByteArray)
      val received =
        Sealed(
          payload,
          security,
          certificate,
          AclCodec.representation,
          charset
        )
      Right(received.message(envelope.from, envelope.to))
    })
  }
}
