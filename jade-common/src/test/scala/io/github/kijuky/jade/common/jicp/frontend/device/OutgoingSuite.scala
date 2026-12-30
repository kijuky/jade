package io.github.kijuky.jade.common.jicp.frontend.device

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.FrontEndOptions
import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.common.jicp.codec.JicpPacket
import io.github.kijuky.jade.common.jicp.codec.PacketType
import io.github.kijuky.jade.common.jicp.frontend.FrontCode
import io.github.kijuky.jade.common.jicp.frontend.FrontCommand
import io.github.kijuky.jade.common.jicp.frontend.FrontEndProperties
import io.github.kijuky.jade.common.jicp.frontend.FrontValue

import java.net.ServerSocket
import java.net.Socket
import java.time.Clock
import java.time.Duration
import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.duration.*
import scala.util.Using

/** FrontEnd のコマンドを送る接続が、途中で切れたときの振る舞いを確かめます。 */
class OutgoingSuite extends munit.FunSuite {

  private given Clock = Clock.systemUTC()
  private given ExecutionContext = ExecutionContext.global

  private val options =
    FrontEndOptions.default.copy(retry = Duration.ofMillis(10))

  private def readOne(socket: Socket): JicpPacket = PacketSocket(socket).read()

  private def reply(
      socket: Socket,
      to: JicpPacket,
      data: Array[Byte]
  ): Unit = {
    val response = JicpPacket(PacketType.Response, 0, data, to.session, None)
    PacketSocket(socket).write(response)
  }

  private val born =
    FrontCommand(FrontCode.BornAgent, Seq(FrontValue.Text("a")))

  // `serve` で相手をする間、FrontEnd からつないで `body` を動かします
  private def linked[A, B](options: FrontEndOptions)(
      serve: ServerSocket => A
  )(body: Outgoing => B): (A, B) =
    Using.resource(ServerSocket(0))(server => {
      val leader = Endpoint.loopback(Port(server.getLocalPort))
      val mediator = Mediator(leader, Security.none, options)
      val incoming =
        Incoming(mediator, options.retry, _ => Future.never, () => ())
      val dormancy = Dormancy(options)
      val served = Future(serve(server))
      val opened = mediator.create(incoming.last).head
      val link = BackEndLink(mediator, opened, incoming, dormancy)
      val outgoing = Outgoing(link, options, dormancy, () => ())
      outgoing.start()
      val result = body(outgoing)
      val received = Await.result(served, 10.seconds)
      outgoing.close()
      (received, result)
    })

  private def created(server: ServerSocket): Socket = {
    val opened = server.accept()
    reply(
      opened,
      readOne(opened),
      FrontEndProperties.write(Seq("mediator-id" -> "BE-1"))
    )
    opened
  }

  // 返事をせずに切ってから、つなぎ直した接続で `answer` を返します。受け取った 2 つを返します
  private def dropping(
      answer: FrontCommand
  ): (Seq[JicpPacket], Future[FrontCommand]) =
    linked(options)(server => {
      val first = created(server)
      val lost = readOne(first)
      first.close()
      val second = server.accept()
      val asked = readOne(second)
      assertEquals(asked.packetType, PacketType.ConnectMediator)
      assertEquals(asked.recipient.map(_.toString), Some("BE-1"))
      reply(second, asked, Array.emptyByteArray)
      val again = readOne(second)
      reply(second, again, FrontCommand.encode(answer))
      Seq(lost, again)
    })(outgoing => Await.ready(outgoing.call(born, false), 10.seconds))

  test("返事が届かずに切れたコマンドは、同じ番号で送り直す") {
    val ok = FrontCommand.ok(FrontValue.Text("a"))
    val (received, answered) = dropping(ok)
    assertEquals(received.map(_.session).distinct.size, 1)
    assertEquals(
      received.map(packet => FrontCommand.decode(packet.data)),
      Seq(born, born)
    )
    assertEquals(Await.result(answered, 1.second), ok)
  }

  test("断られたら、その理由で失敗する") {
    val (_, answered) = dropping(FrontCommand.refused("no agent a"))
    val error =
      intercept[IllegalStateException](Await.result(answered, 1.second))
    assert(error.getMessage.contains("no agent a"))
  }

  test("送るものが無い間は、接続を確かめる") {
    val (packet, _) =
      linked(options.copy(keepAlive = Duration.ofMillis(50)))(server => {
        readOne(created(server))
      })(_ => ())
    assertEquals(packet.packetType, PacketType.KeepAlive)
  }

  test("使わないと接続を閉じて休み、送るときにつなぎ直す") {
    val (types, _) =
      linked(options.copy(dropDown = Some(Duration.ofMillis(50))))(server => {
        val first = created(server)
        val resting = readOne(first)
        reply(first, resting, Array.emptyByteArray)
        assertEquals(first.getInputStream.read(), -1)
        val second = server.accept()
        val asked = readOne(second)
        reply(second, asked, Array.emptyByteArray)
        val sent = readOne(second)
        reply(
          second,
          sent,
          FrontCommand.encode(FrontCommand.ok(FrontValue.Null))
        )
        Seq(resting, asked, sent).map(_.packetType)
      })(outgoing => {
        // 休む前に送ると、休まずに届きます
        Thread.sleep(500)
        Await.ready(outgoing.call(born, false), 10.seconds)
      })
    assertEquals(
      types,
      Seq(PacketType.DropDown, PacketType.ConnectMediator, PacketType.Command)
    )
  }
}
