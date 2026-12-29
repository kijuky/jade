package io.github.kijuky.jade.pekko.jicp.frontend

import org.apache.pekko.actor.typed.ActorSystem
import org.apache.pekko.actor.typed.scaladsl.Behaviors
import org.apache.pekko.stream.scaladsl.Sink
import org.apache.pekko.stream.scaladsl.Source
import org.apache.pekko.util.ByteString

import scala.concurrent.Await
import scala.concurrent.duration.*

class DownstreamSuite extends munit.FunSuite {
  test("取っておいた命令を送り切れない接続は、切る") {
    val system = ActorSystem[Nothing](Behaviors.empty, "downstream")
    try {
      given ActorSystem[?] = system
      val downstream = Downstream(0)
      (1 to 20).foreach(_ => {
        downstream.send(FrontCommand(FrontCode.Synch, Nil))
      })
      val (queue, commands) = Source.queue[ByteString](10).preMaterialize()
      downstream.attach(queue)
      // 接続を切っていれば、入れた分を流して終わります
      val sent = Await.result(commands.runWith(Sink.seq), 10.seconds)
      assert(sent.size < 20, sent.size)
    } finally system.terminate()
  }
}
