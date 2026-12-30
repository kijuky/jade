package io.github.kijuky.jade.zio

import io.github.kijuky.jade.common.df.AgentDescription
import io.github.kijuky.jade.common.df.DfCodec
import io.github.kijuky.jade.common.df.Operation
import io.github.kijuky.jade.common.df.Service
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.common.model.PlatformName
import zio.Duration
import zio.Promise
import zio.Scope
import zio.ZIO

import java.nio.file.Files
import java.nio.file.Path

/** DF の登録を残して、起動し直したプラットフォームで探します。 */
class DirectorySuite extends munit.FunSuite {

  private def asked(
      file: Path,
      operation: Operation,
      description: AgentDescription
  ): ZIO[Scope, Throwable, AclMessage] =
    for {
      platform <- ZioPlatform.local(PlatformName("zio"))
      _ <- platform.persistDirectory(file)
      got <- Promise.make[Nothing, AclMessage]
      df = platform.agentId(LocalName("df"))
      message = DfCodec.message(df, operation, description)
      _ <-
        platform.spawn(
          LocalName("client"),
          ZioAgent(context => {
            context
              .ask(message, Duration.fromSeconds(10))
              .someOrFailException
              .flatMap(got.succeed)
          })
        )
      reply <- got.await
    } yield reply

  test("プラットフォームを起動し直しても、登録が残る") {
    val file = Files.createTempDirectory("df").resolve("df.log")
    val service = Seq(Service("weather"))
    ZioTesting.run(
      asked(file, Operation.Register, AgentDescription(None, service))
    )
    val reply =
      ZioTesting.run(
        asked(file, Operation.Search, AgentDescription(None, service))
      )
    assertEquals(
      DfCodec.readResult(reply.content).map(_.map(_.services)),
      Right(Seq(service))
    )
  }
}
