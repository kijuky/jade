package io.github.kijuky.jade.pekko.interop

import io.github.kijuky.jade.common.Port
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
import io.github.kijuky.jade.scaladsl.*
import io.github.kijuky.jade.scaladsl.Performative as JadePerformative
import jade.core.AID
import org.apache.pekko.actor.typed.scaladsl.Behaviors

import java.util.logging.Level
import java.util.logging.Logger
import scala.concurrent.Await
import scala.concurrent.Promise
import scala.concurrent.duration.*
import scala.util.Using

/** 日本語の名前のエージェントが、HTTP で本物の JADE と往復します。JADE の側では、文字コードを指定しません。 */
class JapaneseNameSuite extends munit.FunSuite {
  private val jadeAddress = s"http://127.0.0.1:${ContainerTools.freePort}/acc"
  private lazy val jade = JadeTools.httpMain("jade", jadeAddress)

  private def start(name: String, definition: ScalaAgent): Unit =
    jade.acceptNewAgent(name, JadeAgent(definition)).start()

  private def withPekko(body: PekkoPlatform => Unit): Unit =
    Using.resource(
      ContainerTools.await(
        PekkoPlatform.start(PlatformName("pekko"), port = Port.Any)
      )
    )(body)

  override def beforeAll(): Unit = {
    // JADE は起動と終了をログに出すので、テストの間は止めます
    Logger.getLogger("").setLevel(Level.OFF)
  }

  override def afterAll(): Unit = {
    jade.getPlatformController.kill()
  }

  test("JADE の依頼人が、Pekko の窓口に尋ねて、答えを受け取る") {
    withPekko(pekko => {
      val desk =
        PekkoAgent(context => {
          Behaviors.receiveMessage[AclMessage](message => {
            val from = message.sender.fold("")(_.name)
            context.send(message.reply(Performative.Inform, s"$from さん"))
            Behaviors.same
          })
        })
      val deskId = ContainerTools.await(pekko.spawn(LocalName("窓口"), desk))
      val got = Promise[Option[(String, String)]]()
      start(
        "依頼人",
        ScalaAgent {
          oneShot {
            val remote = AID(deskId.name, AID.ISGUID)
            deskId.addresses.foreach(remote.addAddresses)
            ask(
              Message(JadePerformative.Request, Seq(remote), "hello"),
              10.seconds
            )(reply => {
              got.success(
                reply.map(found => (found.getSender.getName, found.getContent))
              )
            })
          }
        }
      )
      assertEquals(
        Await.result(got.future, 30.seconds),
        Some(("窓口@pekko", "依頼人@jade さん"))
      )
    })
  }

  test("Pekko の依頼人が、JADE の受付に尋ねて、答えを受け取る") {
    start(
      "受付",
      ScalaAgent {
        answer { case message @ JadePerformative.Request(_) =>
          val from = message.getSender.getName
          message.reply(JadePerformative.Inform, s"$from さん")
        }
      }
    )
    withPekko(pekko => {
      val got = Promise[(Option[String], String)]()
      val desk =
        AgentId("受付@jade", Seq(TransportAddress(jadeAddress)))
      val asker =
        PekkoAgent(context => {
          context.send(AclMessage(Performative.Request, Seq(desk), "hello"))
          Behaviors.receiveMessage[AclMessage](message => {
            got.success((message.sender.map(_.name), message.content))
            Behaviors.stopped
          })
        })
      ContainerTools.await(pekko.spawn(LocalName("依頼人"), asker))
      assertEquals(
        Await.result(got.future, 30.seconds),
        (Some("受付@jade"), "依頼人@pekko さん")
      )
    })
  }
}
