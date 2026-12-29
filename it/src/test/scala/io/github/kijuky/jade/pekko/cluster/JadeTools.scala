package io.github.kijuky.jade.pekko.cluster

import io.github.kijuky.jade.pekko.Port
import io.github.kijuky.jade.pekko.TestClock.given
import io.github.kijuky.jade.scaladsl.*
import io.github.kijuky.jade.scaladsl.Performative as JadePerformative
import io.github.kijuky.jade.scaladsl.Service as JadeService
import jade.core.AID
import jade.core.Profile
import jade.core.ProfileImpl
import jade.wrapper.AgentContainer

import java.nio.file.Files
import scala.concurrent.Await
import scala.concurrent.Promise
import scala.concurrent.duration.*

/** 本物の JADE を同じ JVM で動かすテストの道具です。 */
private[pekko] object JadeTools {

  def jadeEcho: ScalaAgent =
    ScalaAgent {
      register(JadeService("echo", "jade-echo"))
      answer { case message @ JadePerformative.Request(content) =>
        message.reply(JadePerformative.Inform, s"jade:$content")
      }
    }

  def profile(main: Boolean, mainPort: Port): ProfileImpl = {
    val port = if (main) mainPort else ContainerTools.freePort
    val profile = ProfileImpl(main)
    profile.setParameter(Profile.MAIN_HOST, "127.0.0.1")
    profile.setParameter(Profile.MAIN_PORT, mainPort.toString)
    profile.setParameter(Profile.LOCAL_HOST, "127.0.0.1")
    profile.setParameter(Profile.LOCAL_PORT, port.toString)
    profile.setParameter(Profile.PLATFORM_ID, "net")
    profile.setParameter(
      Profile.FILE_DIR,
      s"${Files.createTempDirectory("jade")}/"
    )
    profile.setParameter("nomtp", "true")
    profile
  }

  def jadeAsks(
      container: AgentContainer,
      asker: String,
      to: String
  ): Option[String] = {
    val got = Promise[Option[String]]()
    val definition =
      ScalaAgent {
        oneShot {
          val receiver = AID(to, AID.ISLOCALNAME)
          val request =
            Message(JadePerformative.Request, Seq(receiver), "こんにちは")
          ask(request, 10.seconds)(reply => {
            got.success(reply.flatMap(_.content))
          })
        }
      }
    container.acceptNewAgent(asker, JadeAgent(definition)).start()
    Await.result(got.future, 30.seconds)
  }
}
