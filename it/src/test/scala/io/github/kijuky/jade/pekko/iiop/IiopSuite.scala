package io.github.kijuky.jade.pekko.iiop

import io.github.kijuky.jade.common.Endpoint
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
import io.github.kijuky.jade.pekko.interop.JadeEchoAgent
import io.github.kijuky.jade.pekko.interop.JadeOutput
import io.github.kijuky.jade.pekko.interop.JadeProcesses
import io.github.kijuky.jade.pekko.interop.JadeReadyAgent
import io.github.kijuky.jade.pekko.interop.agents.JadeForeignAsker
import org.apache.pekko.actor.typed.scaladsl.Behaviors

import java.io.File
import java.nio.file.Files
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import scala.annotation.tailrec
import scala.concurrent.duration.*
import scala.concurrent.duration.Duration
import scala.util.Using

/** オリジナルの JADE の IIOP の MTP と、IIOP でメッセージを往復させます。 */
class IiopSuite extends JadeOutput {

  override val munitTimeout: Duration = 90.seconds

  // JADE は起動すると、MTP のアドレスをファイルに書きます
  @tailrec
  private def mtpAddress(file: File, tries: Int): String = {
    val lines =
      Option
        .when(file.exists)(Files.readString(file.toPath))
        .flatMap(_.linesIterator.find(_.startsWith("IOR:")))
    // getOrElse の中で呼ぶと末尾再帰にならないので、match で分けます
    lines match {
      case Some(found) => found
      case None        =>
        assert(tries > 0, s"no IIOP address in $file")
        Thread.sleep(500)
        mtpAddress(file, tries - 1)
    }
  }

  @tailrec
  private def awaitFile(file: File, tries: Int): Unit =
    if (!file.exists) {
      assert(tries > 0, s"$file does not appear")
      Thread.sleep(500)
      awaitFile(file, tries - 1)
    }

  // IIOP の MTP を持つ JADE のプラットフォームを起動して、その MTP のアドレスを渡します
  private def withCorba(body: String => Unit): Unit = {
    val port = ContainerTools.freePort.toString
    val directory = Files.createTempDirectory("iiop")
    // MTP のアドレスは、エージェントより先に書かれます
    val ready = directory.resolve("ready")
    val jade =
      JadeProcesses.boot(
        Seq(
          "-host",
          "127.0.0.1",
          "-port",
          port,
          "-local-host",
          "127.0.0.1",
          "-local-port",
          port,
          "-platform-id",
          "corba",
          "-file-dir",
          s"$directory/",
          "-mtp",
          "jade.mtp.iiop.MessageTransportProtocol",
          "-agents",
          s"answerer:${classOf[JadeEchoAgent].getName};" +
            s"ready:${classOf[JadeReadyAgent].getName}($ready)"
        )
      )
    Using.resource(JadeProcesses.jadeResource(jade))(_ => {
      val file = directory.resolve("MTPs-Main-Container.txt")
      awaitFile(ready.toFile, 60)
      body(mtpAddress(file.toFile, 60))
    })
  }

  test("IIOP で、JADE のエージェントに尋ねて答えを受け取る") {
    Using.resource(
      ContainerTools.await(
        PekkoPlatform.start(PlatformName("orb"), port = Port.Any)
      )
    )(pekko => {
      val ior =
        ContainerTools.await(
          pekko.install(Iiop.at(Endpoint.loopback(Port.Any)))
        )
      withCorba(address => {
        val got = LinkedBlockingQueue[String]()
        // 返事は IIOP で受けたいので、返事の宛先のアドレスを IOR だけにします
        val asker =
          PekkoAgent(context => {
            context.send(
              AclMessage(
                Performative.Request,
                Seq(AgentId("answerer@corba", Seq(TransportAddress(address)))),
                "hello"
              ).copy(replyTo =
                Seq(AgentId("asker@orb", Seq(ior)))
              )
            )
            Behaviors.receiveMessage[AclMessage](message => {
              got.put(message.content)
              Behaviors.same
            })
          })
        ContainerTools.await(pekko.spawn(LocalName("asker"), asker))

        assertEquals(got.poll(30, TimeUnit.SECONDS), "jade:hello")
      })
    })
  }

  test("こちらのメインに参加した JADE のコンテナーから、IIOP の宛先に送れる") {
    Using.resource(
      ContainerTools.await(
        PekkoPlatform.main(PlatformName("net"), port = Port.Any)
      )
    )(main => {
      ContainerTools.await(main.install(Iiop.at(Endpoint.loopback(Port.Any))))
      withCorba(address => {
        val got = LinkedBlockingQueue[String]()
        val judge =
          PekkoAgent(_ => {
            Behaviors.receiveMessage[AclMessage](message => {
              got.put(message.content)
              Behaviors.same
            })
          })
        ContainerTools.await(main.spawn(LocalName("judge"), judge))
        val asker = classOf[JadeForeignAsker].getName
        val container =
          JadeProcesses.startJadeContainer(
            ContainerTools.joinPort(main),
            s"asker:$asker(answerer@corba,$address)"
          )
        Using.resource(JadeProcesses.jadeResource(container))(_ => {
          assertEquals(got.poll(30, TimeUnit.SECONDS), "jade:hello")
        })
      })
    })
  }
}
