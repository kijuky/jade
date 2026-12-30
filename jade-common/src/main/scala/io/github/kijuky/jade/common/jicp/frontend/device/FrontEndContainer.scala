package io.github.kijuky.jade.common.jicp.frontend.device

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.FrontEndOptions
import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.common.jicp.frontend.FrontCode
import io.github.kijuky.jade.common.jicp.frontend.FrontCommand
import io.github.kijuky.jade.common.jicp.frontend.FrontValue
import io.github.kijuky.jade.common.jicp.protocol.NodeService
import io.github.kijuky.jade.common.local.IntraPlatform
import io.github.kijuky.jade.common.local.LocalAgents
import io.github.kijuky.jade.common.local.Registration
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.ContainerName
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.common.model.PlatformName
import io.github.kijuky.jade.common.model.Topic
import io.github.kijuky.jade.common.model.TransportAddress
import io.github.kijuky.jade.common.runtime.Engine
import io.github.kijuky.jade.common.security.crypto.Algorithms

import java.time.Clock
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.concurrent.blocking

/** JADE の分割コンテナーの、FrontEnd の側です。
  *
  * 待ち受けをせず、BackEnd に 2 本の接続を張ります。プラットフォームからは、BackEnd が 1 つのコンテナーに見えます。
  *
  * @param addresses BackEnd が答えた、プラットフォームのアドレスです
  */
private[jade] final class FrontEndContainer private (
    val platformName: PlatformName,
    val name: ContainerName,
    override val addresses: Seq[TransportAddress],
    outgoing: Outgoing,
    incoming: Incoming,
    local: LocalAgents
)(using ExecutionContext)
    extends IntraPlatform {

  /** 待ち受けません。 */
  override val port: Option[Port] = None

  /** BackEnd が、残りの宛先のすべてに配ります。 */
  override val gateway: Option[AclMessage => Unit] =
    Some(message => {
      val sender = message.sender.fold(LocalName(""))(_.localName)
      call(
        false,
        FrontCode.MessageOut,
        FrontValue.Message(message),
        FrontValue.Text(sender)
      ).failed.foreach(error => {
        message.receivers.headOption.foreach(
          local.undeliverable(message, _, error.getMessage)
        )
      })
    })

  override def send(message: AclMessage, receiver: AgentId): Unit =
    gateway.foreach(_.apply(message.copy(receivers = Seq(receiver))))

  override def started(id: AgentId): Future[Unit] =
    born(id.localName, false)

  // JADE は、名前にワイルドカードがあると、別の名前を返します
  private def born(name: LocalName, urgent: Boolean): Future[Unit] =
    call(urgent, FrontCode.BornAgent, FrontValue.Text(name))
      .map(reply => {
        reply.params match {
          case Seq(FrontValue.Text(actual), _*) =>
            require(actual == name.toString, s"$name was renamed to $actual")
          case _ => ()
        }
      })

  override def stopped(id: AgentId): Unit =
    report(FrontCode.DeadAgent, id.localName)

  override def stateChanged(
      localName: LocalName,
      suspended: Boolean
  ): Future[Unit] =
    call(
      false,
      if (suspended) FrontCode.SuspendedAgent else FrontCode.ResumedAgent,
      FrontValue.Text(localName)
    ).map(_ => ())

  override def subscription(
      registration: Registration,
      registered: Boolean
  ): Future[Unit] =
    subscribing(
      registration,
      if (registered) "register" else "deregister",
      false
    )

  private def subscribing(
      registration: Registration,
      method: String,
      urgent: Boolean
  ): Future[Unit] =
    call(
      urgent,
      FrontCode.ServiceInvocation,
      FrontValue.Text(registration.agent.localName),
      FrontValue.Text(NodeService.Topics.wire),
      FrontValue.Text(method),
      FrontValue.Agent(Topic(registration.topic))
    ).map(_ => ())

  /** 作り直された BackEnd に、エージェントと、トピックの登録を通知し直します。ほかの待っているコマンドより先に送ります。
    *
    * JADE の FrontEnd は、トピックの登録は通知し直しません。
    */
  def notifyAgain(): Future[Unit] =
    Future
      .traverse(local.residents)(born(_, true))
      .flatMap(_ => {
        Future.traverse(local.topics.all)(subscribing(_, "register", true))
      })
      .map(_ => ())

  override def keys(algorithms: Algorithms): Future[Option[Array[Byte]]] =
    unsupported("keys")

  override def certify(
      localName: LocalName,
      key: Array[Byte]
  ): Future[Array[Byte]] =
    unsupported("keys")

  override def publicKey(localName: LocalName): Future[Option[Array[Byte]]] =
    unsupported("keys")

  override def mtpInstalled(address: TransportAddress): Future[Unit] =
    unsupported("MTPs")

  override def mtpRemoved(address: TransportAddress): Future[Unit] =
    unsupported("MTPs")

  private def unsupported(what: String): Future[Nothing] =
    Future.failed(
      UnsupportedOperationException(s"$what are not available in a front end")
    )

  private def call(
      urgent: Boolean,
      code: FrontCode,
      params: FrontValue*
  ): Future[FrontCommand] =
    outgoing.call(FrontCommand(code, params), urgent)

  private def report(code: FrontCode, name: LocalName): Unit =
    call(false, code, FrontValue.Text(name)).failed.foreach(error => {
      local.warn(s"cannot report $code of $name: $error")
    })

  override def close(): Future[Unit] = {
    incoming.close()
    outgoing.close()
  }
}

private[jade] object FrontEndContainer {

  /** `leader` に BackEnd を作らせて、つなぎます。 */
  def connect(
      leader: Endpoint,
      security: Security,
      options: FrontEndOptions,
      local: LocalAgents
  )(using engine: Engine, clock: Clock): Future[FrontEndContainer] = {
    given ExecutionContext = engine.executionContext
    val made = Promise[FrontEndContainer]()
    val mediator = Mediator(leader, security, options)
    val dormancy = Dormancy(options)
    Future({
      val (opened, properties) =
        blocking(mediator.create(Incoming.NothingYet))
      // コマンドを送る接続と受ける接続は、つなぎ直すときに、お互いを使います
      lazy val incoming: Incoming =
        Incoming(
          mediator,
          options.retry,
          command => {
            dormancy.touch()
            made.future.flatMap(FrontEndCommands(_, local).handle(command))
          },
          () => outgoing.check()
        )
      lazy val outgoing: Outgoing =
        Outgoing(
          BackEndLink(mediator, opened, incoming, dormancy),
          options,
          dormancy,
          () => {
            engine
              .warn(s"gave up reconnecting to ${leader.host}:${leader.port}")
            local.control.foreach(_.shutdown())
          }
        )
      def text(key: String) = properties.get(key).filter(_.nonEmpty)
      val container =
        FrontEndContainer(
          PlatformName(
            text("platform-id").getOrElse(sys.error("no platform name"))
          ),
          ContainerName(
            text("container-name")
              .orElse(text("mediator-id"))
              .getOrElse("front-end")
          ),
          text("addresses").toSeq
            .flatMap(_.split(';'))
            .map(TransportAddress.apply),
          outgoing,
          incoming,
          local
        )
      made.success(container)
      outgoing.start()
      incoming.start()
      container
    })
  }
}
