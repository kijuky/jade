package io.github.kijuky.jade.zio

import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.common.model.PlatformName
import io.github.kijuky.jade.pekko.PekkoPlatform
import io.github.kijuky.jade.pekko.TestClock.given
import io.github.kijuky.jade.pekko.cluster.ContainerTools
import io.github.kijuky.jade.pekko.security.TestCertificates
import zio.Duration
import zio.Schedule
import zio.Scope
import zio.Task
import zio.ZIO

/** Pekko と ZIO のメインコンテナーが、参加したまま何もしないオリジナルの JADE のコンテナーを、終了するまで外しません。
  *
  * JADE は、生存確認に、終了するまで答えません。待つので、メインコンテナーと TLS の有無の組み合わせを、並べて確かめます。
  */
class IdleContainerSuite extends ZioClusterTools {
  private val Echo = LocalName("jade-echo")

  // コマンドの応答を待つ時間より長くします
  private val Idle = Duration.fromSeconds(35)

  /** @param ask `Echo` に尋ねた答えです
    * @param claim `Echo` の名前でエージェントを起動します。一覧に残っている間は失敗します
    */
  private final case class Main(
      port: Port,
      ask: Task[Option[String]],
      claim: Task[Any]
  )

  private def zio(security: Security): ZIO[Scope, Throwable, Main] =
    ZioPlatform
      .main(PlatformName("net"), any, any, security)
      .map(main => {
        Main(
          main.containerPort.getOrElse(Port.Any),
          ZioTesting.asks(main, "asker", AgentId("jade-echo@net")),
          main.spawn(Echo, ZioTesting.echo("zio"))
        )
      })

  // close は待つので、ZIO のスレッドを止めないように閉じます
  private def pekko(security: Security): ZIO[Scope, Throwable, Main] =
    ZIO
      .acquireRelease(
        ZIO.fromFuture(_ => {
          PekkoPlatform.main(PlatformName("net"), any, Port.Any, 100, security)
        })
      )(main => ZIO.attemptBlocking(main.close()).ignore)
      .map(main => {
        Main(
          ContainerTools.joinPort(main),
          ZIO.attemptBlocking(
            Some(ContainerTools.pekkoAsks(main, "asker", Echo))
          ),
          ZIO.fromFuture(_ => main.spawn(Echo, ContainerTools.echo))
        )
      })

  private def idles(
      jade: JadeNodes,
      start: Security => ZIO[Scope, Throwable, Main]
  ): ZIO[Scope, Throwable, Option[String]] =
    for {
      main <- start(jade.security)
      started <- stoppable(jade.container(main.port))
      (_, stop) = started
      _ <- ZIO.sleep(Idle)
      answer <- main.ask
      kept <- main.claim.isFailure
      _ <- stop
      _ <-
        main.claim.retry(
          Schedule.spaced(Duration.fromMillis(200)) && Schedule.recurs(50)
        )
    } yield answer.filter(_ => kept).map(_.takeWhile(_ != ':'))

  test("何もしない JADE のコンテナーを、終了するまで一覧に残す") {
    val open = JadeNodes(None)
    val secured = JadeNodes(Some(TestCertificates.keyStore))
    val answers =
      ZioTesting.run(Duration.fromSeconds(120))(
        ZIO.foreachPar(
          for {
            jade <- Seq(open, secured)
            start <- Seq(zio, pekko)
          } yield idles(jade, start)
        )(identity)
      )
    assertEquals(answers, Seq.fill(4)(Some("jade")))
  }
}
