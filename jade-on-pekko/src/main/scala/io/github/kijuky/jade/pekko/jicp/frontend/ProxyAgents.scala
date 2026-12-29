// Written with reference to JADE 4.6.0. Notice added on 2026-12-29.
// Copyright (C) 2000 CSELT S.p.A. and Telecom Italia S.p.A. (JADE), 2026 kijuky. LGPL 2.1.

package io.github.kijuky.jade.pekko.jicp.frontend

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentName
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.common.model.Performative
import io.github.kijuky.jade.pekko.AgentContext
import io.github.kijuky.jade.pekko.PekkoAgent
import io.github.kijuky.jade.pekko.PekkoPlatform
import io.github.kijuky.jade.pekko.jicp.frontend.FrontCode
import io.github.kijuky.jade.pekko.jicp.frontend.FrontCommand
import io.github.kijuky.jade.pekko.jicp.frontend.FrontValue
import org.apache.pekko.actor.typed.PostStop
import org.apache.pekko.actor.typed.scaladsl.Behaviors

import java.util.concurrent.atomic.AtomicBoolean
import scala.collection.concurrent.TrieMap
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.util.Failure

/** FrontEnd のエージェントの、代わりのエージェントです。
  *
  * 受け取ったメッセージは FrontEnd に渡します。
  *
  * @param closing コンテナーを閉じているかです
  */
private[pekko] final class ProxyAgents(
    member: PekkoPlatform,
    toFrontEnd: FrontCommand => Unit,
    closing: () => Boolean
) {
  private given ExecutionContext = ExecutionContext.parasitic

  private val agents = TrieMap.empty[String, ProxyAgents.Proxy]
  private val born = TrieMap.empty[String, String]

  def contains(name: LocalName): Boolean =
    agents.contains(AgentName.key(name))

  def context(name: LocalName): Option[Future[AgentContext]] =
    agents.get(AgentName.key(name)).map(_.context)

  /** FrontEnd で終了したエージェントの、代わりを止めます。 */
  def dead(name: LocalName): Unit =
    agents.remove(AgentName.key(name)).foreach(_.stop())

  /** 依頼にあって起動できた、最初のエージェントです。頼まれた名前と、実際の名前の組です。 */
  def welcomed: Seq[(String, String)] =
    born.toSeq

  /** 代わりのエージェントを起動します。 */
  def birth(name: LocalName): Future[Unit] = {
    val started = Promise[AgentContext]()
    val stopped = AtomicBoolean()
    val definition =
      PekkoAgent(context => {
        started.success(context)
        Behaviors
          .receiveMessage[AclMessage](message => {
            if (stopped.get()) Behaviors.stopped
            else {
              toFrontEnd(
                FrontCommand(
                  FrontCode.MessageIn,
                  Seq(
                    FrontValue.Message(message),
                    FrontValue.Text(name)
                  )
                )
              )
              Behaviors.same
            }
          })
          .receiveSignal({ case (_, PostStop) =>
            // AMS の kill-agent で止まったときは、FrontEnd にも終了させます
            if (!stopped.get() && !closing()) {
              agents.remove(AgentName.key(name))
              toFrontEnd(
                FrontCommand(
                  FrontCode.KillAgent,
                  Seq(FrontValue.Text(name))
                )
              )
            }
            Behaviors.same
          })
      })
    val stop =
      () => {
        stopped.set(true)
        // 止める知らせの代わりに、自分宛てに 1 通送ります
        started.future.foreach(context => {
          context.send(AclMessage(Performative.Inform, Seq(context.id), "stop"))
        })
      }
    agents.put(
      AgentName.key(name),
      ProxyAgents.Proxy(started.future, stop)
    )
    member
      .spawn(name, definition)
      .map(_ => ())
      .andThen({ case Failure(_) =>
        agents.remove(AgentName.key(name))
      })
  }

  /** 依頼にあった最初のエージェントを起動します。起動できないものは、飛ばします。 */
  def welcome(specifiers: Seq[String]): Future[Unit] =
    specifiers.foldLeft(Future.unit)((previous, specifier) => {
      val asked = specifier.takeWhile(_ != ':')
      previous.flatMap(_ => {
        birth(LocalName(asked))
          .map(_ => {
            born.put(asked, asked)
            ()
          })
          .recover(_ => ())
      })
    })
}

private[pekko] object ProxyAgents {

  final case class Proxy(context: Future[AgentContext], stop: () => Unit)
}
