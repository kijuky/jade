// Written with reference to JADE 4.6.0. Notice added on 2026-12-29.
// Copyright (C) 2000 CSELT S.p.A. and Telecom Italia S.p.A. (JADE), 2026 kijuky. LGPL 2.1.

package io.github.kijuky.jade.common.jicp.frontend

import io.github.kijuky.jade.common.Host
import io.github.kijuky.jade.common.jicp.codec.JicpPacket
import io.github.kijuky.jade.common.jicp.codec.PacketType
import io.github.kijuky.jade.common.model.MediatorId
import io.github.kijuky.jade.common.model.SessionId
import io.github.kijuky.jade.common.runtime.Engine

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import scala.collection.concurrent.TrieMap
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.duration.*
import scala.concurrent.duration.FiniteDuration

/** 1 つの FrontEnd です。 */
private[jade] final case class FrontEndSession(
    backEnd: BackEnd,
    downstream: Downstream,
    grace: FiniteDuration,
    // 返事を待っている SYNCH の番号です
    synch: AtomicReference[Option[SessionId]]
) {
  // 下りの接続が切れた回数です。猶予のタイマーは、最後の切断のものだけが閉じます
  val disconnections: AtomicInteger = AtomicInteger()

  private val served =
    AtomicReference(Option.empty[(SessionId, Future[Array[Byte]])])

  /** 番号が前のコマンドと同じなら、返事の届かなかったコマンドの再送なので、処理せずに前の返事を返します。 */
  def once(
      number: Option[SessionId]
  )(serve: => Future[Array[Byte]]): Future[Array[Byte]] =
    synchronized {
      served
        .get()
        .filter((last, _) => number.contains(last))
        .fold({
          val answer = serve
          served.set(number.map(_ -> answer))
          answer
        })((_, answer) => answer)
    }
}

/** 接続してきた FrontEnd の一覧です。
  *
  * @param create
  *   依頼の内容から BackEnd を作ります。渡す関数で、FrontEnd にコマンドを送ります
  */
private[jade] final class FrontEndSessions(
    host: Host,
    create: (Map[String, String], FrontCommand => Unit) => Future[BackEnd]
)(using engine: Engine) {
  private given ExecutionContext = engine.executionContext

  private val sessions = TrieMap.empty[MediatorId, FrontEndSession]
  private val numbers = AtomicInteger()

  /** JADE の BackEnd が SYNCH を送るまで、また送り直すまでに待つ時間です。 */
  private val SynchDelay = 1.second

  def get(id: MediatorId): Option[FrontEndSession] =
    sessions.get(id)

  def end(id: MediatorId): Unit = {
    sessions.remove(id).foreach(close)
  }

  private def close(session: FrontEndSession): Unit = {
    session.downstream.close()
    session.backEnd.close()
  }

  def endAll(): Unit =
    sessions.keys.toSeq.foreach(end)

  def start(
      request: JicpPacket
  ): Future[(MediatorId, FrontEndSession)] = {
    val asked = FrontEndProperties.read(request.data)
    val id =
      MediatorId(
        asked.getOrElse(
          "mediator-id",
          s"BE-${host.value}-${numbers.incrementAndGet()}"
        )
      )
    // コマンドの番号は、FrontEnd が最後に受け取ったものの次から始めます
    val next =
      asked
        .get("lastsid")
        .flatMap(_.toIntOption)
        .fold(0)(last => (last + 1) % 16)
    val downstream = Downstream(next)
    end(id)
    create(
      asked,
      command => {
        downstream.send(command)
        // 休んでいる FrontEnd は、起こせません。溜まり始めたら、つなぎ直されるのを待ちます
        if (downstream.wake())
          sessions.get(id).foreach(awaitReturn(id, _))
      }
    ).map(backEnd => {
      val session =
        FrontEndSession(
          backEnd,
          downstream,
          grace(asked),
          AtomicReference(None)
        )
      // 同じ mediator-id の依頼が重なると、先に作ったものが残っているので閉じます
      sessions.put(id, session).foreach(close)
      // 番号を持って来た FrontEnd は、前のコンテナーを失っています。エージェントを通知し直させます
      if (asked.contains("mediator-id")) {
        backEnd.resynchronising()
        synchLater(id, session)
      }
      (id, session)
    })
  }

  /** 再接続されないまま、FrontEnd の指定した時間を過ぎたら、コンテナーを閉じます。 */
  def awaitReturn(id: MediatorId, session: FrontEndSession): Unit = {
    val disconnection = session.disconnections.incrementAndGet()
    engine.after(session.grace)(Future({
      // 作り直されたコンテナーは、閉じません
      if (
        session.disconnections.get() == disconnection &&
        !session.downstream.attached && !session.downstream.resting &&
        get(id).contains(session)
      ) end(id)
    }))
    ()
  }

  // 成功の返事が来るまで、SYNCH を送り直します
  def synchLater(id: MediatorId, session: FrontEndSession): Unit = {
    engine.after(SynchDelay)(Future({
      if (sessions.get(id).contains(session))
        session.synch.set(
          Some(session.downstream.send(FrontCommand(FrontCode.Synch, Nil)))
        )
    }))
    ()
  }

  def answered(
      id: MediatorId,
      session: FrontEndSession,
      packet: JicpPacket
  ): Unit = {
    if (packet.packetType == PacketType.Response)
      session.downstream.answered(packet.session)
    val number = session.synch.get()
    if (
      packet.packetType == PacketType.Response && number.isDefined &&
      packet.session == number && session.synch.compareAndSet(number, None)
    ) {
      if (FrontCommand.decode(packet.data).code == FrontCode.Ok)
        session.backEnd.resynchronised()
      else synchLater(id, session)
    }
  }

  /** 切れた接続が再接続されるのを待つ時間です。FrontEnd の指定が無いときは、JADE と同じ 10 分です。 */
  private def grace(asked: Map[String, String]): FiniteDuration =
    asked
      .get("max-disconnection-time")
      .flatMap(_.toLongOption)
      .fold(10.minutes)(_.millis)
}
