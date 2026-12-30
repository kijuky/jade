package io.github.kijuky.jade.pekko.cluster

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.common.model.PlatformName
import io.github.kijuky.jade.pekko.PekkoAgent
import io.github.kijuky.jade.pekko.PekkoPlatform
import io.github.kijuky.jade.pekko.TestClock.given
import io.github.kijuky.jade.pekko.interop.JadeFlooderAgent
import io.github.kijuky.jade.pekko.interop.JadeOutput
import io.github.kijuky.jade.pekko.interop.JadeProcesses
import io.github.kijuky.jade.zio.ZioPlatform
import io.github.kijuky.jade.zio.ZioTesting
import org.apache.pekko.actor.typed.scaladsl.Behaviors
import zio.Duration
import zio.Queue
import zio.Schedule
import zio.ZIO

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import scala.concurrent.duration.*
import scala.util.Using

/** 本物の JADE が、同じ相手への溜まった送信をまとめて送っても、1 通ずつ順に届きます。 */
class BurstSuite extends JadeOutput {
  override val munitTimeout: FiniteDuration = 90.seconds

  private val Count = 500

  private val expected = Seq.tabulate(Count)(index => (index + 1).toString)

  private def flood(main: Port): Process =
    JadeProcesses.startJadeContainer(
      main,
      s"flooder:${classOf[JadeFlooderAgent].getName}(counter,$Count)"
    )

  test("Pekko のエージェントに、続けて送ったメッセージが順に届く") {
    val got = LinkedBlockingQueue[String]()
    val counter =
      PekkoAgent(_ => {
        Behaviors.receiveMessage[AclMessage](message => {
          got.put(message.content)
          Behaviors.same
        })
      })
    Using.resource(
      ContainerTools.await(
        PekkoPlatform.main(PlatformName("net"), port = Port.Any)
      )
    )(pekko => {
      ContainerTools.await(pekko.spawn(LocalName("counter"), counter))
      val jade = flood(ContainerTools.joinPort(pekko))
      Using.resource(JadeProcesses.jadeResource(jade))(_ => {
        val received =
          Iterator
            .continually(Option(got.poll(10, TimeUnit.SECONDS)))
            .take(Count)
            .takeWhile(_.nonEmpty)
            .flatten
            .toSeq
        assertEquals(received, expected)
      })
    })
  }

  test("ZIO のエージェントに、続けて送ったメッセージが順に届く") {
    val any = Endpoint.loopback(Port.Any)
    val received =
      ZioTesting.run(Duration.fromSeconds(60))(for {
        main <- ZioPlatform.main(PlatformName("net"), any, any)
        got <- Queue.unbounded[AclMessage]
        _ <- main.spawn(LocalName("counter"), ZioTesting.recorder(got))
        _ <-
          ZIO.fromAutoCloseable(ZIO.attemptBlocking({
            JadeProcesses.jadeResource(
              flood(main.containerPort.getOrElse(Port.Any))
            )
          }))
        // 届かないときは、20 秒であきらめて、届いた分を比べます
        _ <-
          got.size
            .repeat(
              Schedule.spaced(Duration.fromMillis(100)) *>
                Schedule.recurUntil[Int](_ >= Count)
            )
            .timeout(Duration.fromSeconds(20))
        messages <- got.takeAll
      } yield messages.map(_.content).toSeq)
    assertEquals(received, expected)
  }
}
