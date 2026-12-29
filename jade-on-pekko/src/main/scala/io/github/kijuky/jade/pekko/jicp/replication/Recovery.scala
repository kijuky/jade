// Written with reference to JADE 4.6.0. Notice added on 2026-12-29.
// Copyright (C) 2000 CSELT S.p.A. and Telecom Italia S.p.A. (JADE), 2026 kijuky. LGPL 2.1.

package io.github.kijuky.jade.pekko.jicp.replication

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Host
import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.jicp.protocol.Command
import io.github.kijuky.jade.common.jicp.protocol.NodeCommand
import io.github.kijuky.jade.common.jicp.protocol.NodeRef
import io.github.kijuky.jade.common.jicp.protocol.Value
import io.github.kijuky.jade.common.local.LocalAgents
import io.github.kijuky.jade.common.model.ContainerName
import io.github.kijuky.jade.common.model.NodeId
import io.github.kijuky.jade.common.model.PlatformName
import io.github.kijuky.jade.common.model.TransportAddress
import io.github.kijuky.jade.pekko.jicp.codec.JicpTransport
import io.github.kijuky.jade.pekko.jicp.registry.ContainerRegistry
import org.apache.pekko.actor.typed.ActorSystem

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicReference
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.jdk.CollectionConverters.*

/** 参加しているコンテナーをファイルに残し、メインコンテナーを起動し直したときに呼び戻します。
  *
  * JADE の FaultRecoveryService と同じく、コンテナーに、元のメインコンテナーは使えないと知らせます。 知らせを受けたコンテナーは、参加し直します。
  */
private[jicp] final class Recovery(
    platformName: PlatformName,
    registry: ContainerRegistry,
    transport: JicpTransport,
    local: LocalAgents
)(using system: ActorSystem[?]) {
  private given ExecutionContext = system.executionContext

  private val store = AtomicReference(Option.empty[Path])

  /** 前回残したコンテナーを呼び戻してから、この後の一覧を `file` に残します。 */
  def persist(file: Path): Future[Unit] = {
    val remembered = read(file)
    store.set(Some(file))
    Future.traverse(remembered)(recall).map(_ => ())
  }

  /** コンテナーが増えるか減るたびに呼びます。 */
  def save(): Unit = {
    store.get().foreach(file => {
      registry
        .read(_.containers.values.toSeq)
        .foreach(write(file, _))
    })
  }

  // 1 行目はプラットフォームの名前で、後はコンテナーの番号とアドレスです
  private def read(file: Path): Seq[NodeRef] =
    if (!Files.exists(file)) Nil
    else {
      Files.readAllLines(file).asScala.toSeq match {
        case `platformName` +: lines =>
          lines.map(_.split('\t').toSeq).collect {
            case Seq(name, id, host, port) =>
              val address = Endpoint(Host(host), Port(port.toInt))
              NodeRef(
                ContainerName(name),
                NodeId(id.toInt),
                platformName,
                Seq(address)
              )
          }
        case _ => Nil
      }
    }

  private def write(file: Path, nodes: Seq[NodeRef]): Unit = {
    val lines =
      nodes.flatMap(node => {
        node.addresses.headOption.map(address => {
          Seq(node.name, node.id, address.host, address.port).mkString("\t")
        })
      })
    // 書いている途中で止まっても、前の内容が残るようにします
    val written = file.resolveSibling(s"${file.getFileName}.new")
    Files.write(written, (platformName +: lines).asJava)
    Files.move(written, file, StandardCopyOption.REPLACE_EXISTING)
    ()
  }

  private def recall(node: NodeRef): Future[Unit] =
    tell(node, own)

  /** コンテナーに、`dead` のメインコンテナーは使えず、こちらが代わりだと知らせます。
    *
    * `dead` がこのアドレスと同じなら、起動し直したという知らせになります。
    */
  def tell(node: NodeRef, dead: TransportAddress): Future[Unit] = {
    val command =
      Command(
        NodeCommand.PlatformManagerDead.code,
        node.id,
        Seq(Value.Text(dead), Value.Text(own))
      )
    transport
      .callAll(node, command)
      .map(_ => ())
      .recover(error => {
        local.warn(s"cannot recall ${node.name}: $error")
      })
  }

  /** このメインコンテナーがコンテナーを受け付ける、`jicp://` で始まるアドレスです。 */
  private def own: TransportAddress =
    TransportAddress(
      s"jicp://${transport.address.host}:${transport.address.port}"
    )
}
