package io.github.kijuky.jade.pekko.delivery

import org.apache.pekko.actor.typed.ActorSystem
import org.apache.pekko.actor.typed.scaladsl.Behaviors

import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.Await
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.concurrent.duration.*

class OutboxesSuite extends munit.FunSuite {
  test("受け付けられなかった task は、理由を知らせる") {
    val system = ActorSystem[Nothing](Behaviors.empty, "outboxes")
    try {
      val outboxes = Outboxes(system)
      val ran = AtomicInteger()
      val dropped = AtomicInteger()
      // 最初の task を終わらせずに、後ろを溜めます
      val gate = Promise[Unit]()
      val count = 5000
      (1 to count).foreach(_ => {
        outboxes.execute("peer", _ => dropped.incrementAndGet())(() => {
          ran.incrementAndGet()
          gate.future
        })
      })
      gate.success(())
      Await.result(outboxes.close(), 30.seconds)
      assert(dropped.get() > 0)
      assertEquals(ran.get() + dropped.get(), count)
    } finally system.terminate()
  }

  test("送り終えた送り先は、残さない") {
    val system = ActorSystem[Nothing](Behaviors.empty, "outboxes")
    try {
      val outboxes = Outboxes(system)
      (1 to 100).foreach(number => {
        outboxes.execute(s"peer$number", sys.error)(() => Future.unit)
      })
      Await.result(outboxes.close(), 30.seconds)
      assertEquals(outboxes.destinations, 0)
    } finally system.terminate()
  }
}
