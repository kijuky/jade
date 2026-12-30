package io.github.kijuky.jade.frontend

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.FrontEndOptions
import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.ContainerName
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.pekko.EchoProvider
import io.github.kijuky.jade.pekko.FrontEndServing
import io.github.kijuky.jade.pekko.FrontEnds
import io.github.kijuky.jade.pekko.HttpFrontEnds
import io.github.kijuky.jade.pekko.PekkoAgent
import io.github.kijuky.jade.pekko.PekkoPlatform
import io.github.kijuky.jade.pekko.TestClock.given
import io.github.kijuky.jade.pekko.cluster.ContainerTools
import org.apache.pekko.actor.typed.scaladsl.Behaviors

import java.util.concurrent.LinkedBlockingQueue

/** 分割コンテナーの FrontEnd になった、Pekko か ZIO のコンテナーです。 */
abstract class Device(
    name: Option[ContainerName],
    agentId: LocalName => AgentId
) extends AutoCloseable {
  val container: String = name.fold("")(_.toString)

  def id(localName: String): AgentId = agentId(LocalName(localName))

  /** `prefix:` を付けて答えるエージェントを起動します。`prefix` はランタイムの名前です。 */
  def echo(localName: String): Unit

  /** `asker` を起動して尋ね、返事の中身を返します。 */
  def ask(asker: String, to: String): String

  /** トピックに登録し、受け取った内容を入れるキューを返します。 */
  def listen(localName: String, topic: AgentId): LinkedBlockingQueue[String]
}

object Device {

  /** 起動の仕方です。
    *
    * @param endpoint メインコンテナーのポートと証明書から、同じランタイムの、FrontEnd を受けるエンドポイントを作ります
    * @param http [[endpoint]] と同じものを、HTTP で待ち受けます
    */
  final case class Kind(
      name: String,
      provider: Class[?],
      open: (Endpoint, FrontEndOptions, Security) => Device,
      endpoint: (Port, Port, Security) => Serving,
      http: (Port, Port, Security) => Serving
  )

  final class Serving(val port: Port, stop: () => Unit) extends AutoCloseable {
    override def close(): Unit = stop()
  }

  val pekko: Kind =
    Kind(
      "pekko",
      classOf[EchoProvider],
      (leader, options, security) => {
        PekkoDevice(
          ContainerTools.await(
            PekkoPlatform.frontEnd(leader, options, security)
          )
        )
      },
      serving(FrontEnds),
      serving(HttpFrontEnds)
    )

  private def serving(
      kind: FrontEndServing
  )(main: Port, at: Port, security: Security): Serving = {
    val made =
      ContainerTools.await(
        kind.serve(Endpoint.loopback(main), Endpoint.loopback(at), security)
      )
    Serving(made.port, () => made.close())
  }

  private final class PekkoDevice(platform: PekkoPlatform)
      extends Device(platform.containerName, platform.agentId) {

    override def echo(localName: String): Unit = {
      ContainerTools.await(
        platform.spawn(LocalName(localName), ContainerTools.echo)
      )
      ()
    }

    override def ask(asker: String, to: String): String =
      ContainerTools.pekkoAsks(platform, asker, to)

    override def listen(
        localName: String,
        topic: AgentId
    ): LinkedBlockingQueue[String] = {
      val got = LinkedBlockingQueue[String]()
      val agent =
        PekkoAgent(context => {
          ContainerTools.await(context.register(topic))
          got.put("ready")
          Behaviors.receiveMessage[AclMessage](message => {
            got.put(message.content)
            Behaviors.same
          })
        })
      ContainerTools.await(platform.spawn(LocalName(localName), agent))
      got
    }

    override def close(): Unit = platform.close()
  }
}
