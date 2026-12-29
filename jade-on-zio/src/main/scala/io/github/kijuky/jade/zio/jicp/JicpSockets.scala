package io.github.kijuky.jade.zio.jicp

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.common.jicp.codec.JicpExchange
import io.github.kijuky.jade.common.jicp.codec.JicpLink
import io.github.kijuky.jade.common.jicp.codec.JicpPacket
import io.github.kijuky.jade.common.jicp.protocol.Command
import scodec.bits.BitVector
import scodec.bits.ByteVector
import zio.Promise
import zio.Scope
import zio.Task
import zio.ZIO

import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import javax.net.ssl.SSLServerSocket
import scala.concurrent.Future

/** JICP の命令を、ソケットで送受信します。送るときは、命令ごとに接続します。 */
private[zio] final class JicpSockets private (
    val address: Endpoint,
    security: Security,
    engine: ZioEngine
) extends JicpLink {
  private val TimeoutMillis = 30_000

  def call(to: Endpoint, command: Command): Future[Command] =
    engine.future(
      ZIO.scoped(
        ZIO
          .fromAutoCloseable(ZIO.attemptBlocking(connect(to)))
          .flatMap(socket => {
            ZIO.attemptBlocking({
              val output = socket.getOutputStream
              output.write(JicpExchange.request(command).encode.toArray)
              output.flush()
              JicpExchange.reply(JicpSockets.next(socket.getInputStream))
            })
          })
      )
    )

  // 受け付けのソケットは Scope で閉じます
  def close(): Future[Unit] =
    Future.unit

  private def connect(to: Endpoint): Socket = {
    val socket =
      security.containers.fold(Socket())(_.getSocketFactory.createSocket())
    socket.connect(
      InetSocketAddress(to.host.value, to.port.number),
      TimeoutMillis
    )
    socket.setSoTimeout(TimeoutMillis)
    socket
  }
}

private[zio] object JicpSockets {
  private val ChunkBytes = 64 * 1024

  /** `at` で命令の受け付けを始めます。`Scope` を閉じると、受け付けをやめ、開いている接続を切ります。
    *
    * 命令に答える口は、後から [[JicpLink.Bind]] で渡します。渡すまでに届いた命令は、待たせます。
    */
  def open(
      at: Endpoint,
      security: Security,
      engine: ZioEngine
  ): ZIO[Scope, Throwable, (JicpSockets, JicpLink.Bind)] =
    for {
      handler <- Promise.make[Nothing, JicpLink.Handler]
      server <- ZIO.fromAutoCloseable(ZIO.attemptBlocking(listen(at, security)))
      _ <- accept(server, handler).forever.forkScoped
      address = Endpoint(at.host, Port(server.getLocalPort))
      link = JicpSockets(address, security, engine)
    } yield (
      link,
      handle => {
        engine.future(handler.succeed(handle).as(link))
      }
    )

  private def listen(at: Endpoint, security: Security): ServerSocket = {
    val host = InetAddress.getByName(at.host.value)
    security.containers.fold(ServerSocket(at.port.number, 50, host))(
      context => {
        val server =
          context.getServerSocketFactory
            .createServerSocket(at.port.number, 50, host)
            .asInstanceOf[SSLServerSocket]
        server.setNeedClientAuth(security.requireClientCertificate)
        server
      }
    )
  }

  private def accept(
      server: ServerSocket,
      handler: Promise[Nothing, JicpLink.Handler]
  ): ZIO[Scope, Throwable, Unit] =
    ZIO
      .attemptBlockingCancelable(server.accept())(ZIO.succeed(server.close()))
      .flatMap(socket => serve(socket, handler).forkScoped.unit)

  // 1 つの接続で命令が続けて来ることがあるので、届いた順に 1 つずつ答えます。
  // こちらからは切りません。返事を書く前に切れてしまうので、相手が切るのを待ちます
  private def serve(
      socket: Socket,
      handler: Promise[Nothing, JicpLink.Handler]
  ): ZIO[Any, Nothing, Unit] =
    ZIO
      .scoped(
        ZIO
          .fromAutoCloseable(ZIO.succeed(socket))
          .flatMap(_ => {
            ZIO.iterate(Option(BitVector.empty))(_.nonEmpty)(rest => {
              read(socket).flatMap(
                _.fold(ZIO.none)(chunk => {
                  JicpPacket.feed(
                    rest.getOrElse(BitVector.empty),
                    chunk
                  ) match {
                    case (left, packets) =>
                      ZIO
                        .foreachDiscard(packets)(answer(socket, handler, _))
                        .as(Some(left))
                  }
                })
              )
            })
          })
      )
      .unit
      .catchAll(error => ZIO.logWarning(s"jicp connection failed: $error"))

  private def read(socket: Socket): Task[Option[ByteVector]] =
    ZIO.attemptBlockingCancelable({
      val buffer = Array.ofDim[Byte](ChunkBytes)
      val count = socket.getInputStream.read(buffer)
      Option.when(count >= 0)(ByteVector(buffer, 0, count))
    })(ZIO.succeed(socket.close()))

  private def answer(
      socket: Socket,
      handler: Promise[Nothing, JicpLink.Handler],
      request: JicpPacket
  ): Task[Unit] =
    handler.await
      .flatMap(handle => {
        ZIO.fromFuture(_ => handle(JicpExchange.command(request)))
      })
      .map(JicpExchange.response(request, _))
      .catchAll(error => {
        ZIO.logWarning(s"cannot handle a command: $error").as(
          JicpExchange.error(error)
        )
      })
      .flatMap(reply => {
        ZIO.attemptBlocking({
          socket.getOutputStream.write(reply.encode.toArray)
          socket.getOutputStream.flush()
        })
      })

  /** 枠が 1 つそろうまで読みます。 */
  def next(input: InputStream): JicpPacket = {
    val packets =
      Iterator
        .continually({
          val buffer = Array.ofDim[Byte](ChunkBytes)
          val count = input.read(buffer)
          if (count < 0) sys.error("the connection closed before a reply")
          ByteVector(buffer, 0, count)
        })
        .scanLeft((BitVector.empty, Vector.empty[JicpPacket]))({
          case ((rest, _), chunk) => JicpPacket.feed(rest, chunk)
        })
        .map((_, found) => found)
        .find(_.nonEmpty)
    packets.flatMap(_.headOption).getOrElse(sys.error("no reply"))
  }
}
