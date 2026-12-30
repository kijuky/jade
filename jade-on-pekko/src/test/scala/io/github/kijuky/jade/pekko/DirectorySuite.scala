package io.github.kijuky.jade.pekko

import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.df.AgentDescription
import io.github.kijuky.jade.common.df.DfCodec
import io.github.kijuky.jade.common.df.Operation
import io.github.kijuky.jade.common.df.Service
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.common.model.PlatformName
import io.github.kijuky.jade.pekko.TestClock.given
import org.apache.pekko.actor.typed.scaladsl.Behaviors

import java.nio.file.Files
import java.nio.file.Path
import scala.concurrent.Await
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.concurrent.duration.*
import scala.util.Using

/** DF の登録を残して、起動し直したプラットフォームで探します。 */
class DirectorySuite extends munit.FunSuite {

  private def await[A](future: Future[A]): A = Await.result(future, 30.seconds)

  private def asked(
      file: Path,
      operation: Operation,
      description: AgentDescription
  ): AclMessage =
    Using.resource(
      await(PekkoPlatform.start(PlatformName("df-kept"), Port.Any))
    )(platform => {
      await(platform.persistDirectory(file))
      val got = Promise[AclMessage]()
      val df = platform.agentId(LocalName("df"))
      await(
        platform.spawn(
          LocalName("client"),
          PekkoAgent(context => {
            context.send(DfCodec.message(df, operation, description))
            Behaviors.receiveMessage[AclMessage](reply => {
              got.trySuccess(reply)
              Behaviors.same
            })
          })
        )
      )
      await(got.future)
    })

  test("プラットフォームを起動し直しても、登録が残る") {
    val file = Files.createTempDirectory("df").resolve("df.log")
    val service = Seq(Service("weather"))
    asked(file, Operation.Register, AgentDescription(None, service))
    val reply = asked(file, Operation.Search, AgentDescription(None, service))
    assertEquals(
      DfCodec.readResult(reply.content).map(_.map(_.services)),
      Right(Seq(service))
    )
  }
}
