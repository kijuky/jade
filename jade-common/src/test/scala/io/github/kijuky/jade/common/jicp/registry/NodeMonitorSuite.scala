package io.github.kijuky.jade.common.jicp.registry

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.jicp.codec.JicpLink
import io.github.kijuky.jade.common.jicp.member.LocalNode
import io.github.kijuky.jade.common.jicp.protocol.Command
import io.github.kijuky.jade.common.jicp.protocol.NodeRef
import io.github.kijuky.jade.common.jicp.protocol.Value
import io.github.kijuky.jade.common.model.ContainerName
import io.github.kijuky.jade.common.model.NodeId
import io.github.kijuky.jade.common.model.PlatformName
import io.github.kijuky.jade.common.runtime.TestEngine

import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import scala.annotation.tailrec
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.concurrent.duration.*
import scala.util.Success

/** 参加しているコンテナーを、終了するか、つながらなくなるまで、一覧に残します。 */
class NodeMonitorSuite extends munit.FunSuite {
  private given TestEngine.type = TestEngine
  private given ExecutionContext = TestEngine.executionContext

  private val name = ContainerName("Container-1")
  private val dropped = Future.failed(IOException("connection reset"))

  /** 待つ生存確認です。`reply` を完了すると、相手が答えたことになります。 */
  private final case class Held(reply: Promise[Command], stop: Future[Unit])

  /** 待つ生存確認を `held` に入れ、すぐに答える生存確認には、`reachable` のときだけ答えます。 */
  private final class FakeLink extends JicpLink {
    val held: LinkedBlockingQueue[Held] = LinkedBlockingQueue[Held]()
    val reachable: AtomicBoolean = AtomicBoolean(true)

    override val address: Endpoint = Endpoint.loopback(Port(1099))

    override def call(to: Endpoint, command: Command): Future[Command] =
      if (reachable.get()) Future.successful(Command.ok(Value.Flag(false)))
      else dropped

    override def hold(
        to: Endpoint,
        command: Command,
        stop: Future[Unit]
    ): Future[Command] = {
      val reply = Promise[Command]()
      held.add(Held(reply, stop))
      Future.firstCompletedOf(Seq(reply.future, stop.flatMap(_ => dropped)))
    }

    override def close(): Future[Unit] = Future.unit

    def next(): Held =
      Option(held.poll(5, TimeUnit.SECONDS)).getOrElse(fail("no ping"))
  }

  private final class Watched {
    val link: FakeLink = FakeLink()
    val node: LocalNode = LocalNode()

    private val registry =
      ContainerRegistry(
        (_, _) => (),
        Registry().add(
          NodeRef(
            name,
            NodeId(1),
            PlatformName("net"),
            Seq(Endpoint.loopback(Port(2001)))
          )
        ).head
      )

    val monitor: NodeMonitor =
      NodeMonitor(registry, link, node, 20.millis)

    monitor.watch(name)

    def listed: Future[Boolean] =
      registry.read(_.containers.contains(name))
  }

  @tailrec
  private def eventually(tries: Int)(done: => Boolean): Unit =
    if (!done) {
      if (tries == 0) fail("still waiting")
      Thread.sleep(20)
      eventually(tries - 1)(done)
    }

  private def leaves(watched: Watched): Unit =
    eventually(200)(watched.listed.value.exists(!_.getOrElse(true)))

  test("答えが来ない間は残し、終了したと答えると外す") {
    val watched = Watched()
    val held = watched.link.next()
    Thread.sleep(200)
    assert(!held.stop.isCompleted)
    assertEquals(watched.listed.value, Some(Success(true)))
    held.reply.success(Command.ok(Value.Flag(true)))
    leaves(watched)
  }

  test("接続だけが切れたなら、外さずに待ち直す") {
    val watched = Watched()
    watched.link.next().reply.completeWith(dropped)
    watched.link.next()
    assertEquals(watched.listed.value, Some(Success(true)))
  }

  test("接続が切れたことが伝わらないまま居なくなっても、外して接続を閉じる") {
    val watched = Watched()
    val held = watched.link.next()
    watched.link.reachable.set(false)
    leaves(watched)
    assert(held.stop.isCompleted)
  }

  test("こちらを閉じると、接続を閉じ、一覧には残す") {
    val watched = Watched()
    val held = watched.link.next()
    watched.node.exit()
    watched.monitor.close()
    assert(held.stop.isCompleted)
    Thread.sleep(200)
    assert(watched.link.held.isEmpty)
    assertEquals(watched.listed.value, Some(Success(true)))
  }

  test("同じ名前のコンテナーが参加し直すと、前の接続を閉じて、1 つだけ待つ") {
    val watched = Watched()
    val before = watched.link.next()
    watched.monitor.watch(name)
    val after = watched.link.next()
    assert(before.stop.isCompleted)
    assert(!after.stop.isCompleted)
    Thread.sleep(200)
    assert(watched.link.held.isEmpty)
    assertEquals(watched.listed.value, Some(Success(true)))
  }
}
