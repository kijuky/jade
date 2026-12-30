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
import java.net.Socket
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.concurrent.blocking
import scala.util.Using

class JicpTransportSuite extends munit.FunSuite {
  private val done = Command.ok(Value.Null)

  // 1 つのコマンドを受けて `answer` を行い、その後に相手が接続を閉じるまで待ちます。閉じると -1 です
  private def serve(server: ServerSocket)(answer: Socket => Unit): Int =
    Using.resource(server.accept())(socket => {
      socket.setSoTimeout(5000)
      socket.getInputStream.read(Array.ofDim[Byte](1024))
      answer(socket)
      socket.getInputStream.read()
    })

  // `answer` をする相手と、そのアドレスと、コマンドを送る側を用意して、`body` の後で閉じます
  private def calling[A](answer: Socket => Unit)(
      body: ExecutionContext ?=> (
          JicpTransport,
          Endpoint,
          Future[Int]
      ) => Future[A]
  ): A = {
    val scope = Scopes.owned.open("caller")
    given Scope = scope
    given ExecutionContext = scope.system.executionContext
    try {
      Using.resource(ServerSocket(0))(server => {
        val closed = Future(blocking(serve(server)(answer)))
        val here = Endpoint.loopback(Port.Any)
        ContainerTools.await(
          JicpTransport
            .bind(here, Security.none, scope.system.log.warn)(_ => Future.never)
            .flatMap(transport => {
              val to = Endpoint.loopback(Port(server.getLocalPort))
              body(transport, to, closed)
            })
        )
      })
    } finally scope.close()
  }

  test("応答を受け取ると、接続を閉じる") {
    val response = JicpExchange.response(JicpExchange.request(done), done)
    val got =
      calling(_.getOutputStream.write(response.frame.toArray))(
        (transport, to, closed) => {
          transport.call(to, done).zip(closed)
        }
      )
    assertEquals(got, (done, -1))
  }

  test("応答を待つのをやめると、接続を閉じる") {
    val stop = Promise[Unit]()
    val got =
      calling(_ => stop.success(()))((transport, to, closed) => {
        transport.hold(to, done, stop.future).failed.zip(closed)
      })
    assertEquals(got.last, -1)
  }
}
