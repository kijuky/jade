package io.github.kijuky.jade.scaladsl

import java.net.ServerSocket
import java.nio.file.Files
import java.util.logging.Level
import java.util.logging.Logger
import scala.concurrent.Await
import scala.concurrent.Promise
import scala.concurrent.duration.DurationInt
import scala.util.Using

class EchoAgent extends ScalaAgent {
  override def setup(): Unit = {
    register(Service("echo", getLocalName))
    answer(Template.performative(Performative.Request))(message => {
      message.reply(
        Performative.Inform,
        s"${argument("prefix").getOrElse("")}${message.content.getOrElse("")}"
      )
    })
  }
}

/** DF で echo を探して 1 回尋ね、結果を引数の Promise に入れます。 */
class AskingAgent extends ScalaAgent {
  override def setup(): Unit = {
    val result = arguments.head.asInstanceOf[Promise[Option[String]]]
    after(10.millis) {
      val request = Message(Performative.Request, search("echo"), "hello")
      ask(request, 10.seconds)(reply => {
        result.success(reply.flatMap(_.content))
      })
    }
  }
}

/** 返事をしない相手に尋ねます。 */
class UnansweredAgent extends ScalaAgent {
  override def setup(): Unit = {
    val result = arguments.head.asInstanceOf[Promise[Option[String]]]
    // 自分宛てに送って受け取るだけで、返信はしません
    onMessage(Template.performative(Performative.Inform))(_ => ())
    oneShot {
      val request = Message(Performative.Inform, Seq(getAID), "no one answers")
      ask(request, 100.millis)(reply => {
        result.success(reply.flatMap(_.content))
      })
    }
  }
}

class PlatformSuite extends munit.FunSuite {

  private def freePort: Int =
    Using.resource(ServerSocket(0))(_.getLocalPort)

  test("エージェント同士が DF で相手を見つけて通信する") {
    // JADE は起動と終了をログに出すので、テストの間は止めます
    Logger.getLogger("").setLevel(Level.OFF)
    Using.resource(Platform.start(freePort, Files.createTempDirectory("jade")))(
      platform => {
        platform.start[EchoAgent]("echo", "prefix=re:")
        val answered = Promise[Option[String]]()
        platform.start[AskingAgent]("asking", answered)
        assertEquals(
          Await.result(answered.future, 30.seconds),
          Some("re:hello")
        )

        val unanswered = Promise[Option[String]]()
        platform.start[UnansweredAgent]("unanswered", unanswered)
        assertEquals(Await.result(unanswered.future, 30.seconds), None)
      }
    )
  }
}
