package io.github.kijuky.jade.wasm

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.wasm.common.mobility.Automaton
import io.github.kijuky.jade.wasm.common.mobility.Effect
import io.github.kijuky.jade.wasm.common.mobility.Reaction
import jade.core.AID
import jade.core.Agent
import jade.core.behaviours.Behaviour
import jade.core.behaviours.CyclicBehaviour
import jade.core.behaviours.WakerBehaviour

import java.util.concurrent.atomic.AtomicReference
import java.util.logging.Logger
import scala.concurrent.duration.FiniteDuration
import scala.util.Failure
import scala.util.Success
import scala.util.Try

/** `Automaton` を、JADE のエージェントとして動かします。
  *
  * @param create 起動したエージェントから、動かすものを作ります
  */
abstract class AutomatonAgent private[wasm] (
    create: AutomatonAgent => Either[String, Automaton]
) extends Agent {
  private val current = AtomicReference(Option.empty[Automaton])
  private val alarm = AtomicReference(Option.empty[Behaviour])

  final override protected def setup(): Unit = {
    create(this).fold(
      problem => {
        log(problem)
        doDelete()
      },
      automaton => {
        val mailbox: Behaviour =
          new CyclicBehaviour(this) {
            override def action(): Unit = {
              Option(receive()).fold(block())(message => {
                AclConversion
                  .read(message)
                  .fold(log, read => react(_.receive(read)))
              })
            }
          }
        addBehaviour(mailbox)
        perform(automaton.begin)
      }
    )
  }

  final override protected def takeDown(): Unit = {
    current.getAndSet(None).foreach(_.close())
  }

  private[wasm] def id: AgentId =
    AclConversion.read(getAID)

  private[wasm] def idOf(name: LocalName): AgentId = {
    val aid = AID(name, AID.ISLOCALNAME)
    getAID.getAddressesArray.foreach(aid.addAddresses)
    AclConversion.read(aid)
  }

  private def react(event: Automaton => Reaction): Unit = {
    current.get().foreach(automaton => perform(event(automaton)))
  }

  private def perform(reaction: Reaction): Unit = {
    current.set(Some(reaction.next))
    reaction.effects.foreach {
      case Effect.Send(message)               => post(message)
      case Effect.WakeAfter(delay)            => wakeAfter(delay)
      case Effect.Spawn(name, agent, refused) => spawn(name, agent, refused)
      case Effect.Log(text)                   => log(text)
      case Effect.Stop                        => doDelete()
    }
  }

  private def post(message: AclMessage): Unit = {
    // 書かれている送信者は使いません。JADE は、書かれていれば、そのまま送るからです
    val made = Try(AclConversion.write(message.copy(sender = Some(id))))
    made match {
      case Success(message) => send(message)
      case Failure(problem) => log(s"cannot send: $problem")
    }
  }

  private def wakeAfter(delay: FiniteDuration): Unit = {
    val next =
      new WakerBehaviour(this, delay.toMillis) {
        override protected def onWake(): Unit = {
          react(_.wake)
        }
      }
    alarm.getAndSet(Some(next)).foreach(removeBehaviour)
    addBehaviour(next)
  }

  private def spawn(
      name: LocalName,
      agent: Automaton,
      refused: () => Option[AclMessage]
  ): Unit = {
    val started =
      Try(
        getContainerController
          .acceptNewAgent(name, new AutomatonAgent(_ => Right(agent)) {})
          .start()
      )
    started.failed.foreach(problem => {
      log(s"cannot start $name: $problem")
      refused().foreach(post)
    })
  }

  private def log(text: String): Unit = {
    AutomatonAgent.logger.info(s"$getLocalName: $text")
  }
}

private object AutomatonAgent {
  private val logger = Logger.getLogger(classOf[AutomatonAgent].getName)
}
