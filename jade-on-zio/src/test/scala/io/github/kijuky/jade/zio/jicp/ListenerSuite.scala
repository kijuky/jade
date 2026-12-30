package io.github.kijuky.jade.zio.jicp

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.zio.ZioTesting
import zio.ZIO

import java.net.InetSocketAddress
import java.net.Socket

class ListenerSuite extends munit.FunSuite {
  private val Clients = 200

  test("受け付ける前に多くの接続が来ても、つなぎ直しを待たせない") {
    val connected =
      ZioTesting.run(for {
        listener <- Listener.open(Endpoint.loopback(Port.Any), Security.none)
        address = InetSocketAddress("127.0.0.1", listener.port.number)
        // OS が捨てた接続は、1 秒後につなぎ直します
        sockets <-
          ZIO.foreach(1 to Clients)(_ => {
            ZIO
              .fromAutoCloseable(ZIO.succeed(Socket()))
              .tap(socket => ZIO.attemptBlocking(socket.connect(address, 500)))
          })
      } yield sockets.count(_.isConnected))
    assertEquals(connected, Clients)
  }
}
