// Written with reference to JADE 4.6.0. Notice added on 2026-12-29.
// Copyright (C) 2000 CSELT S.p.A. and Telecom Italia S.p.A. (JADE), 2026 kijuky. LGPL 2.1.

package io.github.kijuky.jade.pekko.jicp.frontend

import io.github.kijuky.jade.common.Host
import io.github.kijuky.jade.common.jicp.codec.JicpPacket
import io.github.kijuky.jade.common.jicp.codec.PacketType
import io.github.kijuky.jade.common.model.MediatorId
import io.github.kijuky.jade.common.model.SessionId
import io.github.kijuky.jade.pekko.jicp.codec.frame
import io.github.kijuky.jade.pekko.jicp.codec.framing
import org.apache.pekko.actor.typed.ActorSystem
import org.apache.pekko.stream.scaladsl.Flow
import org.apache.pekko.stream.scaladsl.Sink
import org.apache.pekko.stream.scaladsl.Source
import org.apache.pekko.util.ByteString

import java.nio.charset.StandardCharsets
import scala.concurrent.ExecutionContext
import scala.concurrent.Future

/** FrontEnd との 1 本の接続の、やりとりです。 */
private[jicp] final class FrontEndFlows(
    host: Host,
    sessions: FrontEndSessions
)(using system: ActorSystem[?]) {
  private given ExecutionContext = system.executionContext

  /** JADE の `JICPProtocol.NOT_FOUND_ERROR` です。 */
  private val NotFound = "Not-found"

  // 命令を送る側の接続です。応答は SYNCH のものだけを見ます。切れたら、つなぎ直されるのを待ちます
  private def downward(
      id: MediatorId,
      session: FrontEndSession,
      ack: ByteString
  ): Flow[JicpPacket, ByteString, ?] = {
    val (queue, commands) = Source.queue[ByteString](1000).preMaterialize()
    session.downstream.attach(queue)
    val closed =
      Sink.onComplete[JicpPacket](_ => {
        session.downstream.detach(queue)
        // SYNCH の返事は届かないかもしれないので、送り直します
        if (session.synch.getAndSet(None).isDefined)
          sessions.synchLater(id, session)
        val disconnection = session.disconnections.incrementAndGet()
        system.classicSystem.scheduler.scheduleOnce(session.grace)({
          // 作り直されたコンテナーは、閉じません
          if (
            session.disconnections.get() == disconnection &&
            !session.downstream.attached &&
            sessions.get(id).contains(session)
          ) sessions.end(id)
        })
        ()
      })
    Flow.fromSinkAndSourceCoupled(
      Flow[JicpPacket].wireTap(sessions.answered(id, session, _)).to(closed),
      Source.single(ack).concat(commands)
    )
  }

  // 依頼に答えたあとも、同じ接続で FrontEnd の命令を受けます
  // 接続の始めの応答に付ける番号です
  private val HandshakeSession = SessionId(31)

  private def created(request: JicpPacket): Flow[JicpPacket, ByteString, ?] =
    Flow.futureFlow(
      sessions.start(request).map((id, session) => {
        val answer =
          session.backEnd.properties :+ ("mediator-id" -> id) :+
            ("local-host" -> host.value)
        val text = answer.map((key, value) => s"$key=$value").mkString("#")
        Flow[JicpPacket]
          .mapAsync(1)(serve(id, _))
          .mapConcat(_.toList)
          .prepend(Source.single(response(HandshakeSession, text).frame))
      })
    )

  private def connected(
      request: JicpPacket
  ): Flow[JicpPacket, ByteString, ?] = {
    val id = request.recipient.getOrElse(MediatorId(""))
    val ack = response(HandshakeSession, host.value).frame
    sessions
      .get(id)
      .fold(
        Flow.fromSinkAndSource(
          Sink.ignore,
          // FrontEnd は、この文言で BackEnd の作り直しを始めます
          Source.single(
            JicpPacket(
              PacketType.Error,
              0,
              NotFound.getBytes(StandardCharsets.ISO_8859_1)
            ).frame
          )
        )
      )(session => {
        if ((request.info & JicpPacket.Terminated) != 0) {
          sessions.end(id)
          Flow.fromSinkAndSource(Sink.ignore, Source.empty)
        } else if (request.data.headOption.contains(1.toByte))
          downward(id, session, ack)
        else
          Flow[JicpPacket]
            .mapAsync(1)(serve(id, _))
            .mapConcat(_.toList)
            .prepend(Source.single(ack))
      })
  }

  val flow: Flow[ByteString, ByteString, ?] =
    framing
      .prefixAndTail(1)
      .flatMapConcat((first, rest) => {
        first.headOption.fold(Source.empty[ByteString])(request => {
          val handler =
            if (request.packetType == PacketType.CreateMediator)
              created(request)
            else connected(request)
          rest.via(handler)
        })
      })
      .recover(error => {
        system.log.warn(s"a front end connection failed: $error")
        ByteString.empty
      })

  private def response(session: SessionId, text: String): JicpPacket =
    JicpPacket(
      PacketType.Response,
      0,
      text.getBytes(StandardCharsets.ISO_8859_1),
      Some(session),
      None
    )

  // 終了の知らせには、返事をしません
  private def serve(
      id: MediatorId,
      request: JicpPacket
  ): Future[Option[ByteString]] = {
    def reply(data: Array[Byte]) =
      Some(
        JicpPacket(PacketType.Response, 0, data, request.session, None).frame
      )
    if ((request.info & JicpPacket.Terminated) != 0) {
      sessions.end(id)
      Future.successful(None)
    } else if (request.packetType == PacketType.KeepAlive)
      Future.successful(reply(Array.emptyByteArray))
    else
      sessions
        .get(id)
        .fold[Future[Option[ByteString]]](Future.successful(None))(session => {
          Future
            .delegate(session.backEnd.handle(FrontCommand.decode(request.data)))
            .recover(error => FrontCommand.refused(error.toString))
            .map(answer => reply(FrontCommand.encode(answer)))
        })
  }
}
