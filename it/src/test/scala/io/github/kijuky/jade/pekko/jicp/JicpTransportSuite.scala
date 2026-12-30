package io.github.kijuky.jade.pekko.jicp

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.common.jicp.codec.JicpExchange
import io.github.kijuky.jade.common.jicp.protocol.Command
import io.github.kijuky.jade.common.jicp.protocol.Value
import io.github.kijuky.jade.pekko.assembly.Scope
import io.github.kijuky.jade.pekko.assembly.Scopes
import io.github.kijuky.jade.pekko.cluster.ContainerTools
import io.github.kijuky.jade.pekko.jicp.codec.JicpTransport
import io.github.kijuky.jade.pekko.jicp.codec.frame

import java.net.ServerSocket
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.blocking
import scala.util.Using

class JicpTransportSuite extends munit.FunSuite {
  private val done = Command.ok(Value.Null)

  // 1 つのコマンドに答え、その後に相手が接続を閉じるまで待ちます。閉じると -1 です
  private def answer(server: ServerSocket): Int =
    Using.resource(server.accept())(socket => {
      socket.setSoTimeout(5000)
      socket.getInputStream.read(Array.ofDim[Byte](1024))
      val response = JicpExchange.response(JicpExchange.request(done), done)
      socket.getOutputStream.write(response.frame.toArray)
      socket.getInputStream.read()
    })

  test("応答を受け取ると、接続を閉じる") {
    val scope = Scopes.owned.open("caller")
    given Scope = scope
    given ExecutionContext = scope.system.executionContext
    try {
      Using.resource(ServerSocket(0))(server => {
        val closed = Future(blocking(answer(server)))
        val here = Endpoint.loopback(Port.Any)
        val calling =
          for {
            transport <-
              JicpTransport.bind(here, Security.none, scope.system.log.warn)(
                _ => Future.never
              )
            to = Endpoint.loopback(Port(server.getLocalPort))
            reply <- transport.call(to, done)
            end <- closed
          } yield (reply, end)
        assertEquals(ContainerTools.await(calling), (done, -1))
      })
    } finally scope.close()
  }
}
