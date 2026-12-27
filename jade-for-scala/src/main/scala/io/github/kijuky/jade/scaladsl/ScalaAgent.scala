package io.github.kijuky.jade.scaladsl

import jade.core.AID
import jade.core.Agent
import jade.core.behaviours.Behaviour
import jade.core.behaviours.CyclicBehaviour
import jade.core.behaviours.DataStore
import jade.core.behaviours.OneShotBehaviour
import jade.core.behaviours.TickerBehaviour
import jade.core.behaviours.WakerBehaviour
import jade.domain.DFService
import jade.domain.FIPAAgentManagement.DFAgentDescription
import jade.domain.FIPAAgentManagement.ServiceDescription
import jade.lang.acl.ACLMessage
import jade.lang.acl.MessageTemplate
import jade.proto.states.MsgReceiver

import java.util.UUID
import scala.collection.mutable
import scala.concurrent.duration.FiniteDuration

/** Behaviour を関数で書けるようにしたエージェントです。
  *
  * `setup` を override して、下のメソッドで振る舞いを足します。
  * 足した Behaviour は戻り値で受け取れるので、`removeBehaviour` に渡せます。
  */
abstract class ScalaAgent extends Agent {
  private val registered = mutable.Buffer.empty[Service]

  /** 起動時の引数のうち、`key=value` の形のものの値です。 */
  def argument(key: String): Option[String] =
    argumentValues(key).headOption

  def argumentValues(key: String): Seq[String] =
    arguments.collect { case s"$name=$value" if name == key => value }

  /** 起動時の引数です。 */
  def arguments: Seq[AnyRef] =
    Option(getArguments).fold(Nil)(_.toSeq)

  def oneShot(body: => Unit): Behaviour =
    added(new OneShotBehaviour(this) {
      override def action(): Unit = {
        body
      }
    })

  def cyclic(body: Behaviour => Unit): Behaviour =
    added(new CyclicBehaviour(this) {
      override def action(): Unit = {
        body(this)
      }
    })

  /** 条件に合うメッセージが届くたびに `handle` を呼びます。 */
  def onMessage(
      template: MessageTemplate = Template.all
  )(handle: ACLMessage => Unit): Behaviour =
    cyclic(behaviour => {
      Option(receive(template)) match {
        case Some(message) =>
          handle(message)
        case None =>
          behaviour.block()
      }
    })

  /** 条件に合うメッセージに、`handle` が返したメッセージを送り返します。 */
  def answer(
      template: MessageTemplate = Template.all
  )(handle: ACLMessage => ACLMessage): Behaviour =
    onMessage(template)(message => send(handle(message)))

  /** メッセージを送り、その返信を待ちます。時間内に返信が無ければ `None` を渡します。 */
  def ask(message: ACLMessage, timeout: FiniteDuration)(
      onReply: Option[ACLMessage] => Unit
  ): Behaviour = {
    val replyWith =
      Option(message.getReplyWith).getOrElse(UUID.randomUUID().toString)
    message.setReplyWith(replyWith)
    send(message)
    val deadline = System.currentTimeMillis() + timeout.toMillis
    added(
      new MsgReceiver(
        this,
        Template.inReplyTo(replyWith),
        deadline,
        DataStore(),
        replyWith
      ) {
        override protected def handleMessage(reply: ACLMessage): Unit = {
          onReply(Option(reply))
        }
      }
    )
  }

  def after(delay: FiniteDuration)(body: => Unit): Behaviour =
    added(new WakerBehaviour(this, delay.toMillis) {
      override protected def onWake(): Unit = {
        body
      }
    })

  def every(interval: FiniteDuration)(body: => Unit): Behaviour =
    added(new TickerBehaviour(this, interval.toMillis) {
      override protected def onTick(): Unit = {
        body
      }
    })

  /** サービスを DF に登録します。登録した分は、終了するときに取り消します。 */
  def register(services: Service*): Unit = {
    val isFirst = registered.isEmpty
    registered ++= services
    val description = DFAgentDescription()
    description.setName(getAID)
    registered.foreach(service => {
      description.addServices(
        serviceDescription(service.serviceType, service.name)
      )
    })
    if (isFirst) DFService.register(this, description)
    else DFService.modify(this, description)
  }

  /** 指定した種類のサービスを持つエージェントを DF で探します。 */
  def search(serviceType: String): Seq[AID] = {
    val query = DFAgentDescription()
    query.addServices(serviceDescription(serviceType, ""))
    DFService.search(this, query).toSeq.map(_.getName)
  }

  // override するときは super.takeDown() を呼びます
  override protected def takeDown(): Unit = {
    if (registered.nonEmpty) DFService.deregister(this)
  }

  private def serviceDescription(
      serviceType: String,
      name: String
  ): ServiceDescription = {
    val description = ServiceDescription()
    description.setType(serviceType)
    Option.when(name.nonEmpty)(name).foreach(description.setName)
    description
  }

  private def added[B <: Behaviour](behaviour: B): B = {
    addBehaviour(behaviour)
    behaviour
  }
}
