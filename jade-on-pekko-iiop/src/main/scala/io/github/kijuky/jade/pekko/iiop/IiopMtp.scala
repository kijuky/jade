package io.github.kijuky.jade.pekko.iiop

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.delivery.Outboxes
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.TransportAddress
import io.github.kijuky.jade.pekko.assembly.Addresses
import io.github.kijuky.jade.pekko.assembly.PekkoEngine
import io.github.kijuky.jade.pekko.iiop.wire.FIPA.FipaMessage
import io.github.kijuky.jade.pekko.iiop.wire.FIPA.MTSHelper
import io.github.kijuky.jade.pekko.mtp.Mtp
import io.github.kijuky.jade.pekko.mtp.MtpContext
import org.apache.pekko.actor.typed.ActorSystem
import org.apache.pekko.actor.typed.DispatcherSelector
import org.omg.CORBA.ORB

import java.time.Clock
import java.util.Locale
import java.util.Properties
import scala.concurrent.ExecutionContext
import scala.concurrent.Future

/** GlassFish ORB を使う IIOP の MTP です。ORB の呼び出しは待つので、待ってよい dispatcher で動かします。 */
private[iiop] final class IiopMtp private (orb: ORB)(using
    system: ActorSystem[?],
    clock: Clock
) extends Mtp {
  private val blocking: ExecutionContext =
    system.dispatchers.lookup(DispatcherSelector.blocking())

  private given ExecutionContext = system.executionContext

  private val outboxes = Outboxes(PekkoEngine(system))

  private val marshalling = Marshalling(orb)

  override def handles(address: TransportAddress): Boolean = {
    val lower = address.toLowerCase(Locale.ROOT)
    lower.startsWith("ior:") || lower.startsWith("corbaloc:")
  }

  override def send(
      addresses: Seq[TransportAddress],
      to: AgentId,
      message: AclMessage
  )(onFailure: String => Unit): Unit = {
    // 同じ相手への送信は、順番を保ちます
    outboxes.execute(to.name, onFailure)(() => {
      Addresses
        .firstDelivered(addresses)(address => {
          val sent = marshalling.write(to, message, clock.instant())
          Future(post(address, sent))(using blocking).map(_ => None)
        })
        .map(_.foreach(onFailure))
    })
  }

  override def close(): Future[Unit] =
    outboxes
      .close()
      .flatMap(_ => {
        Future {
          orb.shutdown(false)
          orb.destroy()
        }(using blocking)
      })

  // message は返事の無い操作なので、続けて相手の有無を尋ね、その返事で届いたことを確かめます
  private def post(address: String, message: FipaMessage): Unit = {
    val target = MTSHelper.narrow(orb.string_to_object(address))
    target.message(message)
    require(!target._non_existent(), "no such object")
  }
}

private[iiop] object IiopMtp {

  def open(
      at: Endpoint,
      context: MtpContext
  ): Future[(Mtp, TransportAddress)] = {
    val blocking =
      context.system.dispatchers.lookup(DispatcherSelector.blocking())
    Future {
      val orb = start(at)
      val servant = FipaServant(Marshalling(orb), context.inbound, context.warn)
      orb.connect(servant)
      val address = TransportAddress(orb.object_to_string(servant))
      val mtp =
        IiopMtp(orb)(using context.system, context.clock)
      (mtp, address)
    }(using blocking)
  }

  private def start(at: Endpoint): ORB = {
    // 指定が無いと、新しい JDK では ORB が起動できません
    val gmbal = "org.glassfish.gmbal.no.multipleUpperBoundsException"
    System.getProperties.putIfAbsent(gmbal, "true")
    val properties = Properties()
    properties.setProperty("com.sun.corba.ee.ORBServerHost", at.host.value)
    properties.setProperty(
      "com.sun.corba.ee.ORBServerPort",
      at.port.number.toString
    )
    // 応答の無い相手を、待ち続けないようにします
    properties.setProperty(
      "com.sun.corba.ee.transport.ORBWaitForResponseTimeout",
      "30000"
    )
    ORB.init(Array.empty[String], properties)
  }
}
