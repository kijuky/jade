package io.github.kijuky.jade.pekko

import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.delivery.Retention
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.common.model.Performative
import io.github.kijuky.jade.common.model.PlatformName
import org.apache.pekko.actor.typed.scaladsl.Behaviors

import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Duration as JavaDuration
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import scala.concurrent.Await
import scala.concurrent.Future
import scala.concurrent.duration.*
import scala.util.Using

/** 届かなかったメッセージを残して、送り直します。 */
class KeepingSuite extends munit.FunSuite {
  private given Clock = Clock.systemUTC()

  private def await[A](future: Future[A]): A = Await.result(future, 30.seconds)

  private def platform(file: Path, retention: Retention): PekkoPlatform = {
    val made = await(PekkoPlatform.start(PlatformName("kept"), Port.Any))
    await(made.keepMessages(file, 10.minutes)(_ => retention))
    made
  }

  private def recorder(
      got: LinkedBlockingQueue[AclMessage],
      first: AgentContext => Unit
  ): PekkoAgent =
    PekkoAgent(context => {
      first(context)
      Behaviors.receiveMessage[AclMessage](message => {
        got.put(message)
        Behaviors.same
      })
    })

  // 居ないエージェント late に送ります
  private def send(from: PekkoPlatform): LinkedBlockingQueue[AclMessage] = {
    val got = LinkedBlockingQueue[AclMessage]()
    val late = from.agentId(LocalName("late"))
    val message = AclMessage(Performative.Inform, Seq(late), "hello")
    await(from.spawn(LocalName("sender"), recorder(got, _.send(message))))
    got
  }

  test("宛先のエージェントが起動すると届く。起動し直した後でも届く") {
    val file = Files.createTempDirectory("kept").resolve("messages")
    val within = Retention.Within(JavaDuration.ofMinutes(1))
    Using.resource(platform(file, within))(pekko => {
      assertEquals(Option(send(pekko).poll(1, TimeUnit.SECONDS)), None)
    })
    Using.resource(platform(file, within))(pekko => {
      val got = LinkedBlockingQueue[AclMessage]()
      await(pekko.spawn(LocalName("late"), recorder(got, _ => ())))
      assertEquals(got.poll(10, TimeUnit.SECONDS).content, "hello")
    })
  }

  test("残さないものは、これまでどおり送信者に通知する") {
    val file = Files.createTempDirectory("kept").resolve("messages")
    Using.resource(platform(file, Retention.Discard))(pekko => {
      assertEquals(
        send(pekko).poll(10, TimeUnit.SECONDS).performative,
        Performative.Failure
      )
    })
  }
}
