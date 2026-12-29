// Written with reference to JADE 4.6.0. Notice added on 2026-12-29.
// Copyright (C) 2000 CSELT S.p.A. and Telecom Italia S.p.A. (JADE), 2026 kijuky. LGPL 2.1.

package io.github.kijuky.jade.pekko.jicp.frontend

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.common.jicp.protocol.NodeService
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.ClassName
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.common.security.Login
import io.github.kijuky.jade.pekko.PekkoPlatform
import io.github.kijuky.jade.pekko.PlatformEntries
import io.github.kijuky.jade.pekko.jicp.frontend.BackEnd
import io.github.kijuky.jade.pekko.jicp.frontend.FrontCode
import io.github.kijuky.jade.pekko.jicp.frontend.FrontCommand
import io.github.kijuky.jade.pekko.jicp.frontend.FrontValue

import java.time.Clock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.Promise

/** FrontEnd のエージェントの代わりを持つ、1 つのコンテナーです。
  *
  * 代わりのエージェントは、受け取ったメッセージを FrontEnd に渡し、FrontEnd からの送信を代わりに行います。
  */
private[pekko] final class SplitContainer private (
    member: PekkoPlatform,
    toFrontEnd: FrontCommand => Unit
) extends BackEnd {
  private given ExecutionContext = ExecutionContext.parasitic

  private val closing = AtomicBoolean()
  private val proxies = ProxyAgents(member, toFrontEnd, () => closing.get())
  // 知らせ直しの間に届いた、まだ知らないエージェントの送信です
  private val held = AtomicReference(Option.empty[Vector[(AclMessage, String)]])

  override def resynchronising(): Unit =
    held.set(Some(Vector.empty))

  override def resynchronised(): Unit = {
    held
      .getAndSet(None)
      .foreach(_.foreach((message, sender) => {
        proxies.context(LocalName(sender)).foreach(_.foreach(_.send(message)))
      }))
  }

  override def properties: Seq[(String, String)] = {
    val names =
      proxies.welcomed.map((asked, actual) => s"$asked:$actual").mkString(";")
    Seq("platform-id" -> member.name, "addresses" -> member.address) ++
      Option.when(names.nonEmpty)("agents" -> names)
  }

  override def handle(command: FrontCommand): Future[FrontCommand] = {
    val done = FrontCommand.ok(FrontValue.Null)
    (command.code, command.params) match {
      case (FrontCode.BornAgent, Seq(FrontValue.Text(name))) =>
        // 知らせ直しは繰り返されるので、居るエージェントはそのままにします
        val known = held.get().isDefined && proxies.contains(LocalName(name))
        (if (known) Future.unit else proxies.birth(LocalName(name))).map(_ => {
          FrontCommand.ok(FrontValue.Text(name))
        })
      case (FrontCode.DeadAgent, Seq(FrontValue.Text(name))) =>
        proxies.dead(LocalName(name))
        Future.successful(done)
      case (
            FrontCode.MessageOut,
            Seq(FrontValue.Message(message), FrontValue.Text(sender))
          ) =>
        proxies
          .context(LocalName(sender))
          .fold(
            Future.successful(
              if (hold(message, LocalName(sender))) done
              else FrontCommand.refused(s"no agent $sender")
            )
          )(_.map(context => {
            context.send(message)
            done
          }))
      case (
            FrontCode.ServiceInvocation,
            Seq(
              FrontValue.Text(actor),
              FrontValue.Text(NodeService.Topics.wire),
              FrontValue.Text(method),
              FrontValue.Agent(topic)
            )
          ) =>
        subscribe(LocalName(actor), topic, method == "register").map(_ => done)
      case (FrontCode.SuspendedAgent, Seq(FrontValue.Text(name))) =>
        member.stateChanged(LocalName(name), true).map(_ => done)
      case (FrontCode.ResumedAgent, Seq(FrontValue.Text(name))) =>
        member.stateChanged(LocalName(name), false).map(_ => done)
      case (code, _) =>
        Future.successful(FrontCommand.refused(s"unsupported command $code"))
    }
  }

  private def hold(message: AclMessage, sender: LocalName): Boolean =
    held
      .getAndUpdate(_.map(_ :+ (message -> sender)))
      .isDefined

  private def subscribe(
      actor: LocalName,
      topic: AgentId,
      registered: Boolean
  ): Future[Unit] =
    proxies
      .context(LocalName(actor))
      .fold(Future.failed(IllegalStateException(s"no agent $actor")))(
        _.flatMap(context => {
          if (registered) context.register(topic)
          else context.deregister(topic)
        })
      )

  /** AMS の create-agent は、FrontEnd に起動させます。起動すると、FrontEnd が知らせてきます。 */
  private def create(
      name: LocalName,
      className: ClassName,
      arguments: Seq[String]
  ): Future[Unit] = {
    toFrontEnd(
      FrontCommand(
        FrontCode.CreateAgent,
        Seq(
          FrontValue.Text(name),
          FrontValue.Text(className),
          FrontValue.Texts(arguments)
        )
      )
    )
    Future.unit
  }

  /** ほかのコンテナーからの中断と再開を、FrontEnd のエージェントにも行わせます。 */
  private def changed(name: LocalName, suspended: Boolean): Unit = {
    val code =
      if (suspended) FrontCode.SuspendAgent else FrontCode.ResumeAgent
    toFrontEnd(FrontCommand(code, Seq(FrontValue.Text(name))))
  }

  override def close(): Unit = {
    if (closing.compareAndSet(false, true)) {
      // PekkoPlatform の close は待つので、呼んだスレッドを止めないようにします
      Future(member.close())(using ExecutionContext.global)
      ()
    }
  }
}

private[pekko] object SplitContainer {

  def join(
      entries: PlatformEntries,
      leader: Endpoint,
      asked: Map[String, String],
      toFrontEnd: FrontCommand => Unit,
      security: Security,
      login: Option[Login]
  )(using Clock): Future[SplitContainer] = {
    // 参加し終える前には、このコンテナーへの依頼は来ません
    val made = Promise[SplitContainer]()
    entries
      .join(
        leader,
        security,
        _.forwarding(
          (name, className, arguments) => {
            made.future.flatMap(
              _.create(LocalName(name), ClassName(className), arguments)
            )(using
              ExecutionContext.parasitic
            )
          },
          (name, suspended) => {
            made.future.foreach(_.changed(LocalName(name), suspended))(using
              ExecutionContext.parasitic
            )
          }
        ),
        login
      )
      .flatMap(member => {
        val container = SplitContainer(member, toFrontEnd)
        made.success(container)
        val specifiers =
          asked.get("agents").toSeq.flatMap(_.split(';')).filter(_.nonEmpty)
        container.proxies
          .welcome(specifiers)
          .map(_ => container)(using ExecutionContext.parasitic)
      })(using ExecutionContext.parasitic)
  }
}
