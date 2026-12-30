package io.github.kijuky.jade.content

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.content.AllowedClasses
import io.github.kijuky.jade.common.content.JavaContent
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.common.model.Performative
import io.github.kijuky.jade.common.model.PlatformName
import io.github.kijuky.jade.common.model.TransportAddress
import io.github.kijuky.jade.pekko.PekkoAgent
import io.github.kijuky.jade.pekko.PekkoPlatform
import io.github.kijuky.jade.pekko.TestClock.given
import io.github.kijuky.jade.pekko.cluster.ContainerTools
import io.github.kijuky.jade.pekko.cluster.JadeTools
import io.github.kijuky.jade.pekko.interop.JadeOutput
import io.github.kijuky.jade.zio.ZioAgent
import io.github.kijuky.jade.zio.ZioPlatform
import io.github.kijuky.jade.zio.ZioTesting
import jade.core.Agent
import jade.core.behaviours.CyclicBehaviour
import jade.lang.acl.ACLMessage
import org.apache.pekko.actor.typed.scaladsl.Behaviors
import zio.Duration
import zio.Promise

import java.util.ArrayList as JArrayList
import java.util.logging.Level
import java.util.logging.Logger
import scala.concurrent.Promise as FuturePromise
import scala.concurrent.duration.*
import scala.util.Using

/** Java のオブジェクトを載せたメッセージを、JADE の `setContentObject` と `getContentObject` を相手に送り合います。 */
class JavaObjectSuite extends JadeOutput {
  override val munitTimeout: FiniteDuration = 90.seconds

  // 届いたリストに "jade" を足して返します
  private class Adding extends Agent {
    override protected def setup(): Unit = {
      addBehaviour(new CyclicBehaviour(this) {
        override def action(): Unit = {
          Option(receive()).fold(block())(message => {
            val list =
              message.getContentObject.asInstanceOf[JArrayList[String]]
            list.add("jade")
            val reply = message.createReply()
            reply.setPerformative(ACLMessage.INFORM)
            reply.setContentObject(list)
            send(reply)
          })
        }
      })
    }
  }

  private def request(to: AgentId): AclMessage = {
    val list = JArrayList[String]()
    list.add("こんにちは")
    JavaContent.write(AclMessage(Performative.Request, Seq(to), ""), list)
  }

  private def read(message: AclMessage): String =
    JavaContent
      .read[JArrayList[?]](message, AllowedClasses(classOf[JArrayList[?]]))
      .fold(identity, _.toString)

  test("jade-on-pekko が、別のプラットフォームの JADE と HTTP で送り合う") {
    // JADE は起動と終了をログに出すので、テストの間は止めます
    Logger.getLogger("").setLevel(Level.OFF)
    val address = s"http://127.0.0.1:${ContainerTools.freePort}/acc"
    val main = JadeTools.httpMain("jade", address)
    main.acceptNewAgent("adding", Adding()).start()
    val adding = AgentId("adding@jade", Seq(TransportAddress(address)))
    val got = FuturePromise[String]()
    val asker =
      PekkoAgent(context => {
        context.send(request(adding))
        Behaviors.receiveMessage[AclMessage](reply => {
          got.success(read(reply))
          Behaviors.stopped
        })
      })
    try {
      Using.resource(
        ContainerTools.await(
          PekkoPlatform.start(PlatformName("pekko"), port = Port.Any)
        )
      )(platform => {
        ContainerTools.await(platform.spawn(LocalName("asker"), asker))
        assertEquals(ContainerTools.await(got.future), "[こんにちは, jade]")
      })
    } finally {
      main.getPlatformController.kill()
    }
  }

  test("jade-on-zio が、同じプラットフォームの JADE と送り合う") {
    val port = ContainerTools.freePort
    val main = JadeTools.echoMain(port)
    main.acceptNewAgent("adding", Adding()).start()
    try {
      val answer =
        ZioTesting.run(for {
          platform <- ZioPlatform.join(Endpoint.loopback(port))
          got <- Promise.make[Nothing, Option[AclMessage]]
          adding = platform.agentId(LocalName("adding"))
          agent =
            ZioAgent(context => {
              context
                .ask(request(adding), Duration.fromSeconds(10))
                .flatMap(got.succeed)
            })
          _ <- platform.spawn(LocalName("asker"), agent)
          reply <- got.await
        } yield reply.map(read))
      assertEquals(answer, Some("[こんにちは, jade]"))
    } finally {
      main.getPlatformController.kill()
    }
  }
}
