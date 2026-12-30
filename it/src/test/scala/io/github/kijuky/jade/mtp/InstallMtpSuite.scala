package io.github.kijuky.jade.mtp

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.common.model.PlatformName
import io.github.kijuky.jade.pekko.PekkoAgent
import io.github.kijuky.jade.pekko.PekkoPlatform
import io.github.kijuky.jade.pekko.TestClock.given
import io.github.kijuky.jade.pekko.cluster.ContainerTools
import io.github.kijuky.jade.pekko.cluster.JadeTools
import io.github.kijuky.jade.pekko.interop.JadeCorba
import io.github.kijuky.jade.pekko.interop.JadeProcesses
import io.github.kijuky.jade.zio.ZioPlatform
import io.github.kijuky.jade.zio.ZioTesting
import org.apache.pekko.actor.typed.scaladsl.Behaviors
import zio.Duration as ZioDuration
import zio.Queue
import zio.Scope
import zio.ZIO

import scala.concurrent.Promise
import scala.concurrent.duration.*
import scala.util.Using

/** JADE のエージェントが、Pekko と ZIO のコンテナーに、IIOP の MTP を足し、使い、やめさせます。 */
class InstallMtpSuite extends munit.FunSuite {
  override val munitTimeout: FiniteDuration = 120.seconds

  private val corba =
    new Fixture[JadeCorba]("corba") {
      private val started = Promise[JadeCorba]()
      def apply(): JadeCorba = ContainerTools.await(started.future)
      override def beforeAll(): Unit = {
        started.success(JadeCorba.start())
        ()
      }
      override def afterAll(): Unit = apply().close()
    }

  override def munitFixtures: Seq[Fixture[?]] = Seq(corba)

  private val expected =
    "unreachable FAILURE INFORM jade:hello INFORM FAILURE unreachable"

  private def arguments(container: String): Seq[String] =
    Seq(
      container,
      s"corbaloc::127.0.0.1:${ContainerTools.freePort}/",
      corba().address
    )

  // こちらのメインコンテナーに参加した JADE から頼みます
  private def asking(main: Port): AutoCloseable = {
    val written = arguments("Main-Container").mkString(",")
    JadeProcesses.jadeResource(
      JadeProcesses.startJadeContainer(
        main,
        s"asker:${classOf[JadeMtpAgent].getName}($written)"
      )
    )
  }

  // JADE のメインコンテナーから、`join` で参加したコンテナーに頼みます
  private def throughJade(judged: (Endpoint, String => Unit) => String) = {
    val port = ContainerTools.freePort
    val main = JadeTools.echoMain(port)
    val report =
      judged(
        Endpoint.loopback(port),
        container => {
          main
            .createNewAgent(
              "asker",
              classOf[JadeMtpAgent].getName,
              arguments(container).toArray[AnyRef]
            )
            .start()
        }
      )
    main.getPlatformController.kill()
    report
  }

  private def pekkoJudge(platform: PekkoPlatform): Promise[String] = {
    val got = Promise[String]()
    val judge =
      PekkoAgent(_ => {
        Behaviors.receiveMessage[AclMessage](message => {
          got.trySuccess(message.content)
          Behaviors.same
        })
      })
    ContainerTools.await(platform.spawn(LocalName("judge"), judge))
    got
  }

  test("Pekko のメインコンテナーに足す") {
    Using.resource(
      ContainerTools.await(
        PekkoPlatform.main(PlatformName("net"), port = Port.Any)
      )
    )(main => {
      val got = pekkoJudge(main)
      Using.resource(asking(ContainerTools.joinPort(main)))(_ => {
        assertEquals(ContainerTools.await(got.future), expected)
      })
    })
  }

  test("JADE に参加した Pekko のコンテナーに足す") {
    val report =
      throughJade((main, ask) => {
        Using.resource(ContainerTools.await(PekkoPlatform.join(main)))(
          member => {
            val got = pekkoJudge(member)
            member.containerName.foreach(ask)
            ContainerTools.await(got.future)
          }
        )
      })
    assertEquals(report, expected)
  }

  private def zioJudged(
      platform: ZioPlatform
  )(ask: ZIO[Scope, Throwable, Unit]): ZIO[Scope, Throwable, String] =
    for {
      judged <- Queue.unbounded[AclMessage]
      _ <- platform.spawn(LocalName("judge"), ZioTesting.recorder(judged))
      _ <- ask
      report <- judged.take
    } yield report.content

  private val within = ZioDuration.fromSeconds(90)
  private val any = Endpoint.loopback(Port.Any)

  test("ZIO のメインコンテナーに足す") {
    val report =
      ZioTesting.run(within)(for {
        main <- ZioPlatform.main(PlatformName("net"), any, any)
        port = main.containerPort.getOrElse(Port.Any)
        report <-
          zioJudged(main)(
            ZIO.fromAutoCloseable(ZIO.attemptBlocking(asking(port))).unit
          )
      } yield report)
    assertEquals(report, expected)
  }

  test("JADE に参加した ZIO のコンテナーに足す") {
    val report =
      throughJade((main, ask) => {
        ZioTesting.run(within)(for {
          member <- ZioPlatform.join(main)
          report <-
            zioJudged(member)(
              ZIO.attemptBlocking(
                member.containerName.foreach(ask)
              )
            )
        } yield report)
      })
    assertEquals(report, expected)
  }
}
