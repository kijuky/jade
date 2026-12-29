package io.github.kijuky.jade.pekko.ams

import io.github.kijuky.jade.common.acl.Expression
import io.github.kijuky.jade.common.acl.ManagementContent
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.AgentName
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.common.model.Performative
import io.github.kijuky.jade.common.model.PlatformName
import io.github.kijuky.jade.common.model.TransportAddress
import io.github.kijuky.jade.pekko.AgentContext
import io.github.kijuky.jade.pekko.PekkoAgent
import io.github.kijuky.jade.pekko.ams.observation.Introspection
import io.github.kijuky.jade.pekko.concurrent.Conditions.*
import org.apache.pekko.actor.typed.Behavior
import org.apache.pekko.actor.typed.SupervisorStrategy
import org.apache.pekko.actor.typed.scaladsl.Behaviors

import scala.concurrent.ExecutionContext
import scala.concurrent.Future

/** `ams` という名前で動かす、AMS（白いページ）のエージェントです。
  *
  * 名簿は、動いているエージェントに、依頼で変えた分を重ねたものです。
  *
  * @param platform プラットフォームの名前
  * @param address HTTP の MTP の URL
  * @param living 動いているエージェントのローカル名
  */
private[pekko] final class AgentManagementSystem(
    platform: PlatformName,
    address: TransportAddress,
    living: () => Future[Seq[String]],
    management: JadeManagement
) {
  private enum Input {
    case Request(message: AclMessage)
    case Answer(message: AclMessage, living: Seq[String])
    case Refused(message: AclMessage)
  }

  // 依頼で変えた分です。None は、名簿から外したことを表します
  private type Changes = Map[String, Option[AmsDescription]]

  val agent: PekkoAgent =
    PekkoAgent(context => {
      val behavior =
        Behaviors.setup[AclMessage](setup => {
          val registry = setup.spawn(serve(context, Map.empty), "registry")
          Behaviors.receiveMessage[AclMessage](message => {
            message.ontology match {
              case "JADE-Agent-Management" | "jade-mobility-ontology" =>
                management
                  .answer(message)
                  .foreach(context.send)(using setup.executionContext)
              case Introspection.Ontology =>
                val notice = message.reply(Performative.Inform)
                management
                  .watch(
                    message,
                    notice.copy(sender = Some(context.id)),
                    AmsCodec.platform(platform, address)
                  )
                  .foreach(context.send)
              case _ => registry ! Input.Request(message)
            }
            Behaviors.same
          })
        })
      // 依頼 1 件の例外で AMS が止まらないように、続けます
      Behaviors.supervise(behavior).onFailure(SupervisorStrategy.resume)
    })

  // 名簿は非同期に集めるので、AclMessage でない入力を受ける子の actor で処理します
  private def serve(context: AgentContext, changes: Changes): Behavior[Input] =
    Behaviors.receive[Input]((actor, input) => {
      input match {
        case Input.Request(message) =>
          // 状態の変更は、実際のエージェントに反映してから答えます
          val ready =
            changeState(message)
              .flatMap(allowed => {
                living().map(allowed -> _)(using actor.executionContext)
              })(using actor.executionContext)
          actor.pipeToSelf(ready)(result => {
            val (allowed, names) = result.getOrElse(true -> Nil)
            if (allowed) Input.Answer(message, names)
            else Input.Refused(message)
          })
          Behaviors.same
        case Input.Answer(message, names) =>
          val (next, reply) = answer(changes, current(names, changes), message)
          context.send(reply)
          serve(context, next)
        case Input.Refused(message) =>
          context.send(unauthorised(message))
          Behaviors.same
      }
    })

  private def unauthorised(message: AclMessage): AclMessage = {
    val action = ManagementContent.read(message.content).map(_.action)
    action.fold(
      message.reply(Performative.NotUnderstood, _),
      found => {
        val error = ManagementContent.error(found, "unauthorised")
        message.reply(Performative.Failure, error)
      }
    )
  }

  // 断るときは false です
  private def changeState(message: AclMessage): Future[Boolean] =
    ManagementContent
      .read(message.content)
      .toOption
      .filter(_.operation == "modify")
      .flatMap(_.arguments.headOption.map(AmsCodec.read))
      .flatMap(wanted => {
        val suspended =
          Map("suspended" -> true, "active" -> false).get(wanted.state)
        for {
          id <- wanted.name
          to <- suspended
        } yield {
          def change() =
            management.lifecycle
              .changeState(id.localName, to)
              .map(_ => true)(using ExecutionContext.parasitic)
          management.permissions
            .mayChangeState(message.sender, id.localName, to) && change()
        }
      })
      .getOrElse(Future.successful(true))

  // JADE と同じく、指定が無ければ 1 件、負の値は「全部」ですが 100 件までです
  private def limit(request: ManagementContent.Request): Int =
    request.arguments
      .lift(1)
      .flatMap(ManagementContent.fields(_).get(":max-results"))
      .flatMap(_.text.toIntOption)
      .fold(1)(requested => if (requested < 0) 100 else requested)

  private def current(
      names: Seq[String],
      changes: Changes
  ): Map[String, AmsDescription] = {
    val alive =
      names.map(name => {
        val id = AgentId(s"$name@$platform", Seq(address))
        AgentName.key(id.name) -> AmsDescription(Some(id), "active", "")
      })
    changes.foldLeft(alive.toMap)({ case (entries, (key, change)) =>
      change.fold(entries.removed(key))(entries.updated(key, _))
    })
  }

  private def answer(
      changes: Changes,
      entries: Map[String, AmsDescription],
      message: AclMessage
  ): (Changes, AclMessage) =
    ManagementContent
      .read(message.content)
      .fold(
        problem => {
          (changes, message.reply(Performative.NotUnderstood, problem))
        },
        perform(changes, entries, message, _)
      )

  private def perform(
      changes: Changes,
      entries: Map[String, AmsDescription],
      message: AclMessage,
      request: ManagementContent.Request
  ): (Changes, AclMessage) = {
    val wanted =
      request.arguments.headOption.fold(AmsDescription(None, "", ""))(
        AmsCodec.read
      )
    val key = AgentName.key(wanted.name.fold("")(_.name))
    def inform(content: String) =
      message.reply(Performative.Inform, content)
    def change(allowed: Boolean, reason: String, to: Option[AmsDescription]) =
      if (allowed) {
        val done = inform(ManagementContent.done(request.action))
        (changes.updated(key, to), done)
      } else {
        val error = ManagementContent.error(request.action, reason)
        (changes, message.reply(Performative.Failure, error))
      }
    def found(items: Seq[Expression]) =
      (changes, inform(ManagementContent.result(request.action, items)))
    val known = entries.contains(key)
    val describing =
      Set("register", "modify", "deregister").contains(request.operation)
    val permitted =
      !describing || management.permissions.mayDescribe(
        message.sender,
        request.operation,
        wanted.name.fold(LocalName(""))(_.localName)
      )
    request.operation match {
      case _ if !permitted => (changes, unauthorised(message))
      case "register"      => change(!known, "already-registered", Some(wanted))
      case "modify"        => change(known, "not-registered", Some(wanted))
      case "deregister"    => change(known, "not-registered", None)
      case "search"        =>
        val matched = entries.values.filter(_.matches(wanted)).toSeq
        found(matched.take(limit(request)).map(AmsCodec.write))
      case "get-description" => found(Seq(AmsCodec.platform(platform, address)))
      case other => (changes, message.reply(Performative.NotUnderstood, other))
    }
  }
}
