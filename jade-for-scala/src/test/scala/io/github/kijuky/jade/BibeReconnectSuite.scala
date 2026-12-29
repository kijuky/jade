package io.github.kijuky.jade

import jade.imtp.leap.FrontEndStub
import jade.imtp.leap.JICP.BIBEDispatcher
import jade.imtp.leap.JICP.JICPPacket
import jade.imtp.leap.JICP.JICPProtocol
import jade.lang.acl.ACLMessage

import java.net.InetAddress
import java.util.logging.Level
import java.util.logging.Logger
import scala.concurrent.Await
import scala.concurrent.ExecutionContext.Implicits.*
import scala.concurrent.Future
import scala.concurrent.blocking
import scala.concurrent.duration.*

/** 分割コンテナーの FrontEnd が、前の INP を閉じずにつなぎ直したときの、BackEnd からの配送です。 */
class BibeReconnectSuite extends munit.FunSuite {

  /** メインコンテナーに参加しない BackEnd です。 */
  private class BackEnd {
    private val dispatcher = BIBEDispatcher()
    private val stub = FrontEndStub(dispatcher)
    locally {
      val field = classOf[BIBEDispatcher].getDeclaredField("myStub")
      field.setAccessible(true)
      field.set(dispatcher, stub)
    }

    /** FrontEnd の新しい INP をつなぎます。 */
    def connect(): InpConnection = {
      val connection = InpConnection()
      val packet =
        JICPPacket(
          JICPProtocol.CONNECT_MEDIATOR_TYPE,
          JICPProtocol.DEFAULT_INFO,
          Array[Byte](1)
        )
      val connected =
        Future(
          blocking(
            dispatcher.handleIncomingConnection(
              connection,
              packet,
              InetAddress.getLoopbackAddress,
              0
            )
          )
        )
      Await.result(connected, 10.seconds)
      connection
    }

    /** エージェントにメッセージを送ります。返事が来るか、後で配ることになると終わります。 */
    def send(content: String): Future[Unit] = {
      val message = ACLMessage(ACLMessage.INFORM)
      message.setContent(content)
      Future(blocking(stub.messageIn(message, "native")))
    }
  }

  override def beforeAll(): Unit = {
    // 接続が切れたことをログに出すので、テストの間は止めます
    Logger.getLogger("").setLevel(Level.OFF)
  }

  test("返事を待っているコマンドがあっても、新しい INP がつながる") {
    val backEnd = BackEnd()
    val first = backEnd.connect()
    backEnd.send("message-1")
    assertEquals(first.received(), Some((0, "message-1")))

    val second = backEnd.connect()
    assertEquals(second.received(), Some((0, "message-1")))
    second.answer(0)
    backEnd.send("message-2")
    assertEquals(second.received(), Some((1, "message-2")))
  }

  test("ためたコマンドを配り直している途中でも、新しい INP に続きを同じ順で配る") {
    val backEnd = BackEnd()
    Await.result(backEnd.send("message-1"), 10.seconds)
    Await.result(backEnd.send("message-2"), 10.seconds)
    val first = backEnd.connect()
    assertEquals(first.received(), Some((0, "message-1")))
    first.answer(0)
    assertEquals(first.received(), Some((1, "message-2")))

    val second = backEnd.connect()
    assertEquals(second.received(), Some((1, "message-2")))
    second.answer(1)
    backEnd.send("message-3")
    assertEquals(second.received(), Some((2, "message-3")))
  }

  test("配るものが無ければ、つないだ後のコマンドをすぐに配る") {
    val backEnd = BackEnd()
    backEnd.connect()
    val second = backEnd.connect()
    backEnd.send("message-1")
    assertEquals(second.received(), Some((0, "message-1")))
  }
}
