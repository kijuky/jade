// Written with reference to JADE 4.6.0. Notice added on 2026-12-30.
// Copyright (C) 2000 CSELT S.p.A. and Telecom Italia S.p.A. (JADE), 2026 kijuky. LGPL 2.1.

package io.github.kijuky.jade.common.jicp.frontend.http

import io.github.kijuky.jade.common.jicp.codec.JicpPacket
import io.github.kijuky.jade.common.jicp.codec.PacketType
import io.github.kijuky.jade.common.jicp.frontend.FrontEndProperties
import io.github.kijuky.jade.common.jicp.frontend.FrontEndReplies
import io.github.kijuky.jade.common.jicp.frontend.FrontEndSession
import io.github.kijuky.jade.common.model.MediatorId
import io.github.kijuky.jade.common.runtime.Engine

import java.util.concurrent.TimeoutException
import scala.collection.concurrent.TrieMap
import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.duration.*

/** HTTP のリクエストで届いた枠に、応答の枠を返します。JADE の `HTTPFEDispatcher` が相手です。
  *
  * FrontEnd がコマンドを送るリクエストと、BackEnd からのコマンドを受け取るリクエストが、別々に来ます。
  */
private[http] final class HttpExchanges(replies: FrontEndReplies)(using
    engine: Engine
) {
  private given ExecutionContext = engine.executionContext

  private val links = TrieMap.empty[MediatorId, HttpExchanges.Link]

  /** 返すものができるまで、呼び出し元のスレッドを止めます。
    *
    * @return 応答せずに切るときは `None` です。FrontEnd は、つなぎ直しに来ます
    */
  def answer(request: JicpPacket): Option[JicpPacket] =
    request.packetType match {
      case PacketType.CreateMediator  => Some(created(request))
      case PacketType.ConnectMediator => connected(request)
      case PacketType.Command         =>
        Await.result(replies.serve(idOf(request), request), Duration.Inf)
      case _ => link(idOf(request)).flatMap(polled(_, request))
    }

  private def idOf(request: JicpPacket): MediatorId =
    request.recipient.getOrElse(MediatorId(""))

  // 作り直されたか、閉じたコンテナーのものは、使いません
  private def link(id: MediatorId): Option[HttpExchanges.Link] =
    links
      .get(id)
      .filter(found => {
        replies.sessions.get(id).contains(found.session)
      })

  private def created(request: JicpPacket): JicpPacket = {
    // HTTP サーバーのスレッドのクラスローダーでは、コンテナーの設定を読めないことがあります
    val creating = Future.delegate(replies.created(request))
    val (id, answer) = Await.result(creating, 1.minute)
    replies.sessions
      .get(id)
      .foreach(session => {
        val asked = FrontEndProperties.read(request.data)
        val link =
          HttpExchanges.Link(
            session,
            HttpPoll(),
            HttpExchanges.keepAlive(asked)
          )
        links.put(id, link)
        session.downstream.attach(link.poll)
        watch(id, link, 0)
      })
    answer
  }

  private def connected(request: JicpPacket): Option[JicpPacket] =
    replies.connected(request) match {
      case FrontEndReplies.Connection.Unknown => Some(replies.notFound)
      case FrontEndReplies.Connection.Ended   => None
      case FrontEndReplies.Connection.Downward(_, _) |
          FrontEndReplies.Connection.Upward(_) =>
        link(idOf(request)).foreach(_.poll.reset())
        Some(replies.ack)
    }

  private def polled(
      link: HttpExchanges.Link,
      request: JicpPacket
  ): Option[JicpPacket] = {
    val id = idOf(request)
    replies.sessions.answered(id, link.session, request)
    if ((request.info & JicpPacket.Terminated) != 0) {
      replies.sessions.end(id)
      None
    } else {
      val next = link.poll.next(request.session)
      try Await.result(next.future, link.keepAlive)
      catch {
        case _: TimeoutException =>
          // 入れ違いにコマンドが来ていれば、それを返します
          next.trySuccess(Some(HttpExchanges.StillHere))
          Await.result(next.future, Duration.Zero)
      }
    }
  }

  // FrontEnd は、確かめる応答を受けると、すぐに次のリクエストを送ってきます。
  // 待たせているリクエストの無いことが続いたら、居なくなったとみなします
  private def watch(
      id: MediatorId,
      link: HttpExchanges.Link,
      missed: Int
  ): Unit = {
    engine.after(link.session.grace / HttpExchanges.Checks)(Future({
      val now = if (link.poll.waiting) 0 else missed + 1
      if (!replies.sessions.get(id).contains(link.session))
        links.remove(id, link)
      else if (now > HttpExchanges.Checks) replies.sessions.end(id)
      else watch(id, link, now)
    }))
    ()
  }
}

private object HttpExchanges {

  /** つなぎ直しを待つ時間の間に、何回確かめるかです。 */
  private val Checks = 4

  private val StillHere =
    JicpPacket(PacketType.KeepAlive, 0, Array.emptyByteArray)

  private final case class Link(
      session: FrontEndSession,
      poll: HttpPoll,
      keepAlive: FiniteDuration
  )

  /** FrontEnd の指定が無いときは、JADE と同じ 1 分です。0 なら確かめません。 */
  private def keepAlive(asked: Map[String, String]): FiniteDuration =
    asked
      .get("keep-alive-time")
      .flatMap(_.toLongOption)
      .fold(1.minute)(millis => {
        if (millis > 0) millis.millis else 1.day
      })
}
