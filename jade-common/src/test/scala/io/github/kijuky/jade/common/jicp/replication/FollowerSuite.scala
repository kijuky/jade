package io.github.kijuky.jade.common.jicp.replication

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.jicp.codec.JicpLink
import io.github.kijuky.jade.common.jicp.protocol.Command
import io.github.kijuky.jade.common.jicp.protocol.ContainerId
import io.github.kijuky.jade.common.jicp.protocol.ManagerAddress
import io.github.kijuky.jade.common.jicp.protocol.NodeCommand
import io.github.kijuky.jade.common.jicp.protocol.NodeRef
import io.github.kijuky.jade.common.jicp.protocol.PlatformCommand
import io.github.kijuky.jade.common.jicp.protocol.Value
import io.github.kijuky.jade.common.jicp.registry.Services
import io.github.kijuky.jade.common.model.ContainerName
import io.github.kijuky.jade.common.model.NodeId
import io.github.kijuky.jade.common.model.PlatformName
import io.github.kijuky.jade.common.runtime.Engine
import io.github.kijuky.jade.common.runtime.TestEngine

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.concurrent.duration.*

/** 後ろのバックアップが、先のバックアップの引き継ぎを見ているときの動きです。 */
class FollowerSuite extends munit.FunSuite {
  private val old = Endpoint.loopback(Port(1099))
  private val promoted = Endpoint.loopback(Port(1100))
  private val own = Endpoint.loopback(Port(1101))
  private val platformName = PlatformName("net")

  /** 監視の間隔を 100 分の 1 にします。 */
  private given Engine {
    override def executionContext: ExecutionContext =
      TestEngine.executionContext
    override def after[A](delay: FiniteDuration)(
        task: => Future[A]
    ): Future[A] =
      TestEngine.after(delay / 100)(task)
    override def warn(message: String): Unit = ()
  }

  private def node(name: String, id: Int, at: Endpoint): NodeRef =
    NodeRef(ContainerName(name), NodeId(id), platformName, Seq(at))

  /** 落ちたメインコンテナーと、それを引き継ぐ先のバックアップです。
    *
    * 落ちたメインコンテナーへの `noticed` 回目の生存確認が失敗する直前に、先のバックアップが引き継いだと通知します。
    *
    * @param silent 引き継いだメインコンテナーが、最初に答えない生存確認の回数です
    */
  private final class TakenOver(
      noticed: Int,
      silent: Int,
      handler: JicpLink.Handler
  ) extends JicpLink {
    private val failed = AtomicInteger()
    private val asked = AtomicInteger()

    /** 引き継いだメインコンテナーが、続けて答えると開きます。 */
    val followed: CountDownLatch = CountDownLatch(10)

    override val address: Endpoint = own

    override def close(): Future[Unit] = Future.unit

    /** 監視には使わない、応答を待ち続けるコマンドです。 */
    def hold(
        to: Endpoint,
        command: Command,
        stop: Future[Unit]
    ): Future[Command] =
      Future.failed(UnsupportedOperationException(s"$to $command $stop"))

    override def call(to: Endpoint, command: Command): Future[Command] =
      PlatformCommand
        .of(command.code)
        .filter(_ => command.objectId == NodeId.Platform)
        .fold(answer(Value.Null))({
          case PlatformCommand.GetPlatformName => answer(Value.Text("net"))
          case PlatformCommand.AddReplica      =>
            // バックアップの登録に答える前に、ここまでのコンテナーを通知します
            joined(node("Main-Container", 1, old), Value.Null)
            joined(
              node("Container-1", 2, promoted),
              Services.standbyDescriptions
            )
            answer(Value.Null)
          case PlatformCommand.AddNode => answer(Value.Text("Container-2"))
          case _                       => ping(to)
        })

    private def ping(to: Endpoint): Future[Command] =
      if (to == old) {
        if (failed.incrementAndGet() == noticed) notifyTakeover()
        Future.failed(RuntimeException("connection refused"))
      } else if (asked.incrementAndGet() <= silent)
        Future.failed(RuntimeException("connection refused"))
      else {
        followed.countDown()
        answer(Value.Null)
      }

    private def answer(value: Value): Future[Command] =
      Future.successful(Command.ok(value))

    private def joined(added: NodeRef, services: Value): Unit = {
      val description =
        Value.NodeDescription(
          added,
          ContainerId(added.name, added.addresses.head.host),
          None
        )
      tell(
        Command(
          PlatformCommand.AddNode.code,
          NodeId.Platform,
          Seq(description, services, Value.Flag(true))
        )
      )
    }

    private def notifyTakeover(): Unit =
      tell(
        Command(
          NodeCommand.PlatformManagerDead.code,
          NodeId(3),
          Seq(old, promoted).map(at => Value.Text(ManagerAddress.write(at)))
        )
      )

    private def tell(command: Command): Unit = {
      Await.result(handler(command), 10.seconds)
      ()
    }
  }

  (1 to 3).foreach(noticed => {
    test(s"$noticed 回目の生存確認の失敗と同時に、先のバックアップが引き継いでも、自分は引き継がない") {
      staysBehind(noticed, 0)
    }
  })

  test("落ちたメインコンテナーへの失敗を、引き継いだメインコンテナーの分に数えない") {
    staysBehind(2, 2)
  }

  private def staysBehind(noticed: Int, silent: Int): Unit = {
    val linked = Promise[TakenOver]()
    val watching =
      Await.result(
        Follower.watch(
          old,
          handler => {
            linked.success(TakenOver(noticed, silent, handler))
            linked.future
          }
        ),
        10.seconds
      )
    val link = Await.result(linked.future, 10.seconds)
    val followed = link.followed.await(10, TimeUnit.SECONDS)
    val taken = watching.lost.isCompleted
    Await.result(watching.leave(), 10.seconds)
    assert(!taken, "took over while the new main container was alive")
    assert(followed, "did not follow the new main container")
  }
}
