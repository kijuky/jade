package io.github.kijuky.jade.common.jicp.frontend

import io.github.kijuky.jade.common.Host
import io.github.kijuky.jade.common.jicp.codec.JicpPacket
import io.github.kijuky.jade.common.jicp.codec.PacketType
import io.github.kijuky.jade.common.model.SessionId
import io.github.kijuky.jade.common.runtime.Engine
import io.github.kijuky.jade.common.runtime.TestEngine

import scala.concurrent.Await
import scala.concurrent.Future
import scala.concurrent.duration.*

/** FrontEnd からのコマンドを、二重に処理しないことを確かめます。 */
class FrontEndRepliesSuite extends munit.FunSuite {

  private given Engine = TestEngine

  test("同じ番号で送り直されたコマンドには、前の返事を返す") {
    val backEnd = FakeBackEnd()
    val sessions =
      FrontEndSessions(
        Host.Loopback,
        (_, _) => Future.successful(backEnd)
      )
    val replies = FrontEndReplies(Host.Loopback, sessions)
    val creation =
      JicpPacket(PacketType.CreateMediator, 0, Array.emptyByteArray)
    val (id, _) = Await.result(replies.created(creation), 5.seconds)
    // 処理した後の、処理した数を返します
    def ask(number: Int): Int = {
      val request =
        JicpPacket(
          PacketType.Command,
          0,
          FrontCommand.encode(FrontCommand.ok(FrontValue.Null)),
          Some(SessionId(number)),
          None
        )
      val reply = Await.result(replies.serve(id, request), 5.seconds)
      assertEquals(reply.flatMap(_.session), request.session)
      backEnd.handled.get()
    }
    assertEquals(Seq(0, 0, 1, 1, 0).map(ask), Seq(1, 1, 2, 2, 3))
  }
}
