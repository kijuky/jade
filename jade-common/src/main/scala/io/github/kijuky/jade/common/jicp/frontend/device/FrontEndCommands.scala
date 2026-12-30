package io.github.kijuky.jade.common.jicp.frontend.device

import io.github.kijuky.jade.common.jicp.frontend.FrontCode
import io.github.kijuky.jade.common.jicp.frontend.FrontCommand
import io.github.kijuky.jade.common.jicp.frontend.FrontValue
import io.github.kijuky.jade.common.local.AgentControl
import io.github.kijuky.jade.common.local.LocalAgents
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.ClassName
import io.github.kijuky.jade.common.model.LocalName

import scala.concurrent.ExecutionContext
import scala.concurrent.Future

/** BackEnd からのコマンドを、FrontEnd のエージェントに反映します。 */
private[device] final class FrontEndCommands(
    container: FrontEndContainer,
    local: LocalAgents
)(using ExecutionContext) {
  private val done = FrontCommand.ok(FrontValue.Null)

  /** BackEnd からのコマンドを処理します。 */
  def handle(command: FrontCommand): Future[FrontCommand] =
    (command.code, command.params) match {
      case (
            FrontCode.MessageIn,
            Seq(FrontValue.Message(message), FrontValue.Text(receiver), _*)
          ) =>
        val to = AgentId(s"$receiver@${container.platformName}")
        Future.successful(
          found(
            local.deliver(message, to),
            receiver
          )
        )
      case (
            FrontCode.CreateAgent,
            FrontValue.Text(name) +: FrontValue.Text(className) +: rest
          ) =>
        val arguments =
          rest.collectFirst({ case FrontValue.Texts(values) => values })
        local.control
          .flatMap(
            _.create(
              LocalName(name),
              ClassName(className),
              arguments.getOrElse(Nil)
            )
          )
          .map(_ => done)
      case (FrontCode.KillAgent, FrontValue.Text(name) +: _) =>
        changed(name, _.kill(LocalName(name)))
      case (FrontCode.SuspendAgent, FrontValue.Text(name) +: _) =>
        changed(name, _.suspend(LocalName(name)))
      case (FrontCode.ResumeAgent, FrontValue.Text(name) +: _) =>
        changed(name, _.resume(LocalName(name)))
      case (FrontCode.Exit, _) =>
        local.control.map(control => {
          control.shutdown()
          done
        })
      case (FrontCode.Synch, _) =>
        // 作り直された BackEnd は、これを待ってから、待たせた送信を配ります
        container.notifyAgain().map(_ => done)
      case (code, _) =>
        Future.successful(FrontCommand.failed(s"unsupported command $code"))
    }

  private def changed(
      name: String,
      change: AgentControl => Future[Boolean]
  ): Future[FrontCommand] =
    local.control.flatMap(change).map(found(_, name))

  private def found(there: Boolean, name: String): FrontCommand =
    if (there) done else FrontCommand.refused(s"no agent $name")
}
