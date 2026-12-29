package io.github.kijuky.jade.zio

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.common.model.PlatformName
import io.github.kijuky.jade.pekko.interop.JadeProcesses
import io.github.kijuky.jade.pekko.interop.agents.JadeSnifferAgent
import io.github.kijuky.jade.pekko.interop.agents.JadeWatcherAgent
import zio.Duration
import zio.Queue
import zio.ZIO

import scala.concurrent.duration.*

/** 本物の JADE の監視の道具が、ZIO のメインコンテナーから出来事を受け取ります。 */
class ZioObservationSuite extends munit.FunSuite {
  override val munitTimeout: FiniteDuration = 120.seconds

  test("JADE の監視の道具が、ZIO のプラットフォームの出来事を受け取る") {
    val provider = classOf[EchoProvider].getName
    assertEquals(
      judged(s"watcher:${classOf[JadeWatcherAgent].getName}($provider)"),
      Seq(
        "first=Meta_Reset-Events",
        "containers=Main-Container,Container-1",
        "mtps=1",
        "born=ams,df,judge,watcher,zio-echo",
        "made@Main-Container,Suspended-Agent,Resumed-Agent,Dead-Agent",
        "remote@Container-1,Suspended-Agent,Resumed-Agent,Dead-Agent",
        "Added-MTP,Removed-MTP"
      ).mkString(" ")
    )
  }

  test("JADE の Sniffer と Introspector の依頼で、ZIO のエージェントの通信と状態を知らせる") {
    assertEquals(
      judged(s"sniffer:${classOf[JadeSnifferAgent].getName}(zio-echo)"),
      Seq(
        "sniff=INFORM,sniffer>zio-echo:posted,zio-echo>sniffer:sent,INFORM",
        "sniff=INFORM,sniffer>watched:posted,watched>sniffer:sent,INFORM",
        "debug=INFORM,Active->Suspended,Suspended->Active,sniffer>zio-echo:posted,sniffer>zio-echo:received,zio-echo>sniffer:sent",
        "member=INFORM"
      ).mkString(" ")
    )
  }

  // 同じ JVM の JADE は前のテストの状態が残るので、JADE のコンテナーは別の JVM で起動します
  private def judged(agents: String): String = {
    val any = Endpoint.loopback(Port.Any)
    ZioTesting.run(Duration.fromSeconds(100))(for {
      main <- ZioPlatform.main(PlatformName("net"), any, any)
      _ <- main.spawn(LocalName("zio-echo"), ZioTesting.echo("zio"))
      got <- Queue.unbounded[AclMessage]
      _ <- main.spawn(LocalName("judge"), ZioTesting.recorder(got))
      port = main.containerPort.getOrElse(Port.Any)
      _ <-
        ZIO.fromAutoCloseable(ZIO.attemptBlocking({
          JadeProcesses.jadeResource(
            JadeProcesses.startJadeContainer(port, agents)
          )
        }))
      report <- got.take
    } yield report.content)
  }
}
