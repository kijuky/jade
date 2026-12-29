package io.github.kijuky.jade.zio.agents

import io.github.kijuky.jade.common.acl.AgentIdentifier
import io.github.kijuky.jade.common.acl.ManagementContent
import io.github.kijuky.jade.common.ams.AmsCodec
import io.github.kijuky.jade.common.ams.AmsRegistry
import io.github.kijuky.jade.common.ams.ManagementRequest
import io.github.kijuky.jade.common.jicp.protocol.ContainerId
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.AgentName
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.common.model.Performative
import io.github.kijuky.jade.zio.ZioAgent
import io.github.kijuky.jade.zio.ZioAgentProvider
import zio.Task
import zio.UIO
import zio.ZIO

/** AMS が使う、プラットフォームの操作です。 */
private[zio] trait AgentControl {

  /** このコンテナーです。 */
  def container: ContainerId

  /** このプラットフォームのエージェントの識別子です。 */
  def id(name: LocalName): AgentId

  def names: UIO[Seq[String]]

  def spawn(name: LocalName, agent: ZioAgent): Task[AgentId]

  def kill(name: LocalName): UIO[Boolean]
}

/** `ams` という名前で動かす、AMS（白いページ）のエージェントです。名簿の答え方は jade-on-pekko と共有します。
  *
  * JADE の管理の操作（JADE-Agent-Management）は、コンテナーの場所、エージェントの場所、作成、終了に答えます。
  */
private[zio] final class Management(
    registry: AmsRegistry,
    control: AgentControl,
    loader: ClassLoader
) {

  val agent: ZioAgent =
    ZioAgent(context => {
      ZIO.iterate(Map.empty: AmsRegistry.Changes)(_ => true)(changes => {
        context.receive.flatMap(message => {
          answer(changes, message).flatMap((next, reply) => {
            context.send(reply).as(next)
          })
        })
      })
    })

  private def answer(
      changes: AmsRegistry.Changes,
      message: AclMessage
  ): UIO[(AmsRegistry.Changes, AclMessage)] =
    message.ontology match {
      case "JADE-Agent-Management" => manage(message).map(changes -> _)
      case _                       =>
        control.names.map(registry.answer(changes, _, message))
    }

  private def manage(message: AclMessage): UIO[AclMessage] =
    ManagementContent
      .read(message.content)
      .fold(
        problem =>
          ZIO.succeed(message.reply(Performative.NotUnderstood, problem)),
        content => {
          val main = control.container.name
          ManagementRequest
            .read(content, main)
            .fold(
              ZIO.succeed(
                message.reply(Performative.NotUnderstood, content.operation)
              )
            )(
              perform(content, _).map(
                ManagementRequest.reply(message, content, _)
              )
            )
        }
      )

  // 操作に失敗したか、このプラットフォームでできない操作なら、中身が `None` になります
  private def perform(
      content: ManagementContent.Request,
      request: ManagementRequest
  ): UIO[Option[String]] = {
    val here = control.container
    def done(result: Boolean) =
      Option.when(result)(ManagementContent.done(content.action))
    def known(name: LocalName) =
      control.names.map(_.exists(AgentName.key(_) == AgentName.key(name)))
    request match {
      case ManagementRequest.QueryLocations =>
        val found = Seq(AmsCodec.container(here))
        ZIO.some(ManagementContent.result(content.action, found))
      case ManagementRequest.QueryAgentsOn(container) =>
        control.names.map(names => {
          val found =
            names.map(name => {
              AgentIdentifier.write(control.id(LocalName(name)))
            })
          Option.when(container == here.name)(
            ManagementContent.result(content.action, found)
          )
        })
      case ManagementRequest.WhereIs(name) =>
        known(name).map(Option.when(_)({
          ManagementContent.value(content.action, AmsCodec.container(here))
        }))
      case ManagementRequest.Create(container, name, className, arguments) =>
        ZioAgentProvider
          .create(className, arguments, loader)
          .filter(_ => container == here.name)
          .fold(ZIO.none)(control.spawn(name, _).isSuccess.map(done))
      case ManagementRequest.Kill(name) => control.kill(name).map(done)
      case _                            => ZIO.none
    }
  }
}
