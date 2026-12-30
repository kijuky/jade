package io.github.kijuky.jade.dialogue

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.zio.ZioAgent
import io.github.kijuky.jade.zio.ZioPlatform
import io.github.kijuky.jade.zio.ZioTesting
import zio.Promise
import zio.Task
import zio.ZIO

/** jade-on-zio の対話のプロトコルを、JADE の `jade.proto` を相手に確かめます。 */
class ZioDialogueSuite extends DuetSuite {
  private val duet =
    Duet[Task]([A] => (work: () => A) => ZIO.attempt(work()))

  test("JADE の jade.proto と、5 つのプロトコルをどちらからも始められる") {
    talks(duet.cancelled)((port, peer, meets) => {
      ZioTesting.run(for {
        platform <- ZioPlatform.join(Endpoint.loopback(port))
        told <- Promise.make[Nothing, String]
        agent =
          ZioAgent(context => {
            val initiating =
              context
                .run(duet.initiate(platform.agentId(LocalName(peer))))
                .flatMap(told.succeed)
            ZIO.foreachParDiscard(duet.responders)(context.run) <&> initiating
          })
        _ <- platform.spawn(LocalName("duet"), agent)
        result <- told.await
        _ <- ZIO.attempt(assertEquals(result, Duet.Initiated))
        _ <- ZIO.attemptBlocking(meets())
      } yield ())
    })
  }
}
