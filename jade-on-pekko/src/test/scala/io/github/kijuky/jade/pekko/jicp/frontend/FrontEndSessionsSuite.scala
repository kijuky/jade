package io.github.kijuky.jade.pekko.jicp.frontend

import io.github.kijuky.jade.pekko.Host
import io.github.kijuky.jade.pekko.jicp.codec.JicpPacket
import io.github.kijuky.jade.pekko.jicp.codec.PacketType
import org.apache.pekko.actor.typed.ActorSystem
import org.apache.pekko.actor.typed.scaladsl.Behaviors

import java.nio.charset.StandardCharsets
import scala.concurrent.Await
import scala.concurrent.Promise
import scala.concurrent.duration.*

class FrontEndSessionsSuite extends munit.FunSuite {
  test("同じ mediator-id の作成が重なっても、BackEnd は残らない") {
    val system = ActorSystem[Nothing](Behaviors.empty, "front-ends")
    try {
      val made = Seq.fill(2)(Promise[BackEnd]())
      val waiting = made.iterator
      val sessions =
        FrontEndSessions(Host("localhost"), (_, _) => waiting.next().future)(
          using system
        )
      val request =
        JicpPacket(
          PacketType.CreateMediator,
          0,
          "mediator-id=one".getBytes(StandardCharsets.ISO_8859_1)
        )
      val started = made.map(_ => sessions.start(request))
      val backEnds =
        made.map(promise => {
          val backEnd = FakeBackEnd()
          promise.success(backEnd)
          backEnd
        })
      started.foreach(Await.result(_, 10.seconds))
      sessions.endAll()
      assertEquals(backEnds.map(_.closed.get()), Seq(true, true))
    } finally system.terminate()
  }
}
