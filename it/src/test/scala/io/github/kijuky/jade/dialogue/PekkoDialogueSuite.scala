package io.github.kijuky.jade.dialogue

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.dialogue.Dialogue
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.pekko.Dialogues
import io.github.kijuky.jade.pekko.PekkoAgent
import io.github.kijuky.jade.pekko.PekkoPlatform
import io.github.kijuky.jade.pekko.TestClock.given
import io.github.kijuky.jade.pekko.cluster.ContainerTools

import scala.concurrent.Future
import scala.concurrent.Promise
import scala.util.Using

/** jade-on-pekko の対話のプロトコルを、JADE の `jade.proto` を相手に確かめます。 */
class PekkoDialogueSuite extends DuetSuite {
  private val duet =
    Duet[Future]([A] => (work: () => A) => Future.successful(work()))

  test("JADE の jade.proto と、5 つのプロトコルをどちらからも始められる") {
    talks(duet.cancelled)((port, peer, meets) => {
      Using.resource(
        ContainerTools.await(PekkoPlatform.join(Endpoint.loopback(port)))
      )(platform => {
        val told = Promise[String]()
        val agent =
          PekkoAgent(context => {
            val initiating =
              duet
                .initiate(platform.agentId(LocalName(peer)))
                .flatMap(result => {
                  Dialogue.perform(Future.successful(told.success(result)))
                })
            Dialogues.run(context)((duet.responders :+ initiating)*)
          })
        ContainerTools.await(platform.spawn(LocalName("duet"), agent))
        assertEquals(ContainerTools.await(told.future), Duet.Initiated)
        meets()
      })
    })
  }
}
