package io.github.kijuky.jade.pekko.interop

import io.github.kijuky.jade.pekko.PekkoAgent
import io.github.kijuky.jade.pekko.PekkoPlatform
import io.github.kijuky.jade.pekko.Port
import io.github.kijuky.jade.pekko.TestClock.given
import io.github.kijuky.jade.pekko.cluster.ContainerTools
import io.github.kijuky.jade.pekko.df.AgentDescription
import io.github.kijuky.jade.pekko.df.DfCodec
import io.github.kijuky.jade.pekko.df.Operation
import io.github.kijuky.jade.pekko.df.Service
import io.github.kijuky.jade.pekko.interop.agents.JadeFederationAgent
import io.github.kijuky.jade.pekko.model.AclMessage
import io.github.kijuky.jade.pekko.model.AgentId
import io.github.kijuky.jade.pekko.model.LocalName
import io.github.kijuky.jade.pekko.model.Performative
import io.github.kijuky.jade.pekko.model.PlatformName
import io.github.kijuky.jade.pekko.model.TransportAddress
import io.github.kijuky.jade.scaladsl.*
import io.github.kijuky.jade.scaladsl.Performative as JadePerformative
import jade.core.AID
import jade.core.Profile
import jade.core.ProfileImpl
import jade.core.Runtime as JadeRuntime
import jade.lang.acl.ACLMessage
import org.apache.pekko.actor.typed.Behavior
import org.apache.pekko.actor.typed.scaladsl.Behaviors

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.logging.Level
import java.util.logging.Logger
import scala.concurrent.Await
import scala.concurrent.Promise
import scala.concurrent.duration.*
import scala.util.Using

/** 本物の JADE のプラットフォームと、HTTP でメッセージを往復させます。 */
class InteropSuite extends munit.FunSuite {

  private val echo =
    PekkoAgent(context => {
      Behaviors.receiveMessage[AclMessage] {
        case message @ Performative.Request(content) =>
          context.send(message.reply(Performative.Inform, s"pekko:$content"))
          Behaviors.same
        case _ => Behaviors.unhandled
      }
    })

  // JADE は封筒に指定が無いと US-ASCII で送るので、日本語は UTF-8 を指定します
  private def utf8(message: ACLMessage): ACLMessage = {
    message.setDefaultEnvelope()
    message.getEnvelope.setPayloadEncoding(StandardCharsets.UTF_8.name)
    message
  }

  test("JADE と Pekko のエージェントが、両方向で尋ねて答える") {
    // JADE は起動と終了をログに出すので、テストの間は止めます
    Logger.getLogger("").setLevel(Level.OFF)
    Using.resource(
      ContainerTools.await(
        PekkoPlatform.start(PlatformName("pekko"), port = Port.Any)
      )
    )(pekko => {
      val echoId = ContainerTools.await(pekko.spawn(LocalName("echo"), echo))
      val jadePort = ContainerTools.freePort
      val jadeAddress = s"http://127.0.0.1:${ContainerTools.freePort}/acc"

      val profile = ProfileImpl()
      profile.setParameter(Profile.MAIN_HOST, "127.0.0.1")
      profile.setParameter(Profile.MAIN_PORT, jadePort.toString)
      profile.setParameter(Profile.LOCAL_HOST, "127.0.0.1")
      profile.setParameter(Profile.LOCAL_PORT, jadePort.toString)
      profile.setParameter(Profile.PLATFORM_ID, "jade")
      profile.setParameter(
        Profile.FILE_DIR,
        s"${Files.createTempDirectory("jade")}/"
      )
      profile.setParameter(
        Profile.MTPS,
        s"jade.mtp.http.MessageTransportProtocol($jadeAddress)"
      )
      val runtime = JadeRuntime.instance()
      runtime.setCloseVM(false)
      val container = runtime.createMainContainer(profile)

      def start(name: String, definition: ScalaAgent): Unit = {
        container.acceptNewAgent(name, JadeAgent(definition)).start()
      }

      // JADE から Pekko へ
      val jadeGot = Promise[Option[String]]()
      start(
        "asker",
        ScalaAgent {
          oneShot {
            val remote = AID(echoId.name, AID.ISGUID)
            echoId.addresses.foreach(remote.addAddresses)
            val request =
              Message(JadePerformative.Request, Seq(remote), "こんにちは \"JADE\"")
            utf8(request)
            ask(request, 10.seconds)(reply => {
              jadeGot.success(reply.flatMap(_.content))
            })
          }
        }
      )
      assertEquals(
        Await.result(jadeGot.future, 30.seconds),
        Some("pekko:こんにちは \"JADE\"")
      )

      // Pekko から JADE へ
      start(
        "answerer",
        ScalaAgent {
          answer { case message @ JadePerformative.Request(content) =>
            utf8(message.reply(JadePerformative.Inform, s"jade:$content"))
          }
        }
      )
      val pekkoGot = Promise[String]()
      val asker =
        PekkoAgent(context => {
          context.send(
            AclMessage(
              performative = Performative.Request,
              receivers =
                Seq(
                  AgentId("answerer@jade", Seq(TransportAddress(jadeAddress)))
                ),
              content = "こんにちは"
            )
          )
          Behaviors.receiveMessage[AclMessage](message => {
            pekkoGot.success(message.content)
            Behaviors.stopped
          })
        })
      ContainerTools.await(pekko.spawn(LocalName("asker"), asker))
      assertEquals(Await.result(pekkoGot.future, 30.seconds), "jade:こんにちは")

      // JADE の DF と Pekko の DF を、たがいの子にします
      val jadeDf = AgentId("df@jade", Seq(TransportAddress(jadeAddress)))
      val pekkoDf = pekko.agentId(LocalName("df"))
      val registered = Promise[Unit]()
      val registrar =
        PekkoAgent(context => {
          context.send(
            DfCodec.message(
              pekkoDf,
              Operation.Register,
              AgentDescription(Some(echoId), Seq(Service("echo")))
            )
          )
          context.send(
            // JADE の DF は、名前の無いサービスを断ります
            DfCodec.message(
              jadeDf,
              Operation.Register,
              AgentDescription(
                Some(pekkoDf),
                Seq(Service("fipa-df", "pekko-df"))
              )
            )
          )
          def rest(left: Int): Behavior[AclMessage] =
            Behaviors.receiveMessage[AclMessage](_ => {
              if (left > 1) rest(left - 1)
              else {
                registered.success(())
                Behaviors.stopped
              }
            })
          rest(2)
        })
      ContainerTools.await(pekko.spawn(LocalName("registrar"), registrar))
      Await.result(registered.future, 30.seconds)

      val federated = Promise[String]()
      val far = AID(pekkoDf.name, AID.ISGUID)
      pekkoDf.addresses.foreach(far.addAddresses)
      container
        .acceptNewAgent(
          "federating",
          JadeFederationAgent(far, jadeAddress, federated)
        )
        .start()
      assertEquals(
        Await.result(federated.future, 30.seconds),
        "far=echo,federating near=echo,federating batches=1,0"
      )

      container.getPlatformController.kill()
    })
  }
}
