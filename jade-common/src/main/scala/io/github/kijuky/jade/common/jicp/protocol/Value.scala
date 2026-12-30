// Written with reference to JADE 4.6.0. Notice added on 2026-12-29.
// Copyright (C) 2000 CSELT S.p.A. and Telecom Italia S.p.A. (JADE), 2026 kijuky. LGPL 2.1.

package io.github.kijuky.jade.common.jicp.protocol

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Host
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.ClassName
import io.github.kijuky.jade.common.model.ContainerName
import io.github.kijuky.jade.common.model.NodeId
import io.github.kijuky.jade.common.model.PlatformName
import io.github.kijuky.jade.common.model.TransportAddress
import io.github.kijuky.jade.common.security.Credentials
import scodec.bits.ByteVector

private[jade] final case class ContainerId(name: ContainerName, address: Host)

/** 別の JVM にあるノードの参照です。`id` はそのノードへの命令の宛先番号です。 */
private[jade] final case class NodeRef(
    name: ContainerName,
    id: NodeId,
    platform: PlatformName,
    addresses: Seq[Endpoint]
)

private[jade] object NodeRef {

  /** まだ名前の無いコンテナーが名乗る名前です。 */
  val Unnamed: ContainerName = ContainerName("No-Name")
}

/** MTP の名前、実装のクラス名、受け口のアドレス、扱うプロトコルです。 */
private[jade] final case class MtpDescriptor(
    name: String,
    className: ClassName,
    addresses: Seq[TransportAddress],
    protocols: Seq[String]
)

/** 通信で送る値です。型の番号は JADE の `jade.imtp.leap.Serializer` にあります。 */
private[jade] enum Value {
  case Null
  case Text(value: String)
  case Flag(value: Boolean)
  case Number(value: Int)
  case Agent(id: AgentId)
  case Container(id: ContainerId)
  case Agents(ids: Seq[AgentId])
  case Containers(ids: Seq[ContainerId])
  case Many(values: Seq[Value])
  case Address(address: Endpoint)

  /** JADE のサービスの説明です。クラス名は JADE のものを名乗ります。 */
  case Service(name: String, serviceClass: String)

  /** 相手のサービスを呼び出すための代理です。 */
  case Slice(proxyClass: String, node: NodeRef)

  case Node(node: NodeRef)

  /** ノードの登録で送る説明です。 */
  case NodeDescription(
      node: NodeRef,
      container: ContainerId,
      owner: Option[Credentials]
  )

  case Horizontal(command: HorizontalCommand)

  /** 配送するメッセージです。 */
  case Message(payload: AclMessage)

  /** 同じ相手への、まとめて届いたメッセージです。JADE は、送信が溜まるとまとめて送ります。こちらからは送りません。 */
  case Messages(payloads: Seq[AclMessage])

  /** 外のプラットフォームから来たメッセージのエンベロープです。本体の表現と文字コードを持ちます。 */
  /** @param representation
    *   本文の表現です。空なら、LEAP の形です
    * @param properties
    *   利用者定義の項目です
    */
  case Envelope(
      representation: String,
      encoding: String,
      to: Seq[AgentId],
      from: Option[AgentId],
      properties: Seq[(String, Value)]
  )

  /** Java の直列化で送る値です。受け取った中身は読みません。命令の応答では、例外です。 */
  case Serialized(data: ByteVector)

  case Bytes(data: ByteVector)

  /** MTP の説明です。別のプラットフォームへの経路を、コンテナーに知らせます。 */
  case Mtp(descriptor: MtpDescriptor)

  /** 中身を解釈しない値です。 */
  case Opaque
}

/** @param requester
  *   命令を起こした利用者の principal と証明です。JADE-S は、これで権限を確かめます
  */
private[jade] final case class HorizontalCommand(
    service: String,
    name: String,
    params: Seq[Value],
    requester: Option[(Value, Value)]
)

/** コンテナー間の命令と、その応答です。 */
private[jade] final case class Command(
    code: Int,
    objectId: NodeId,
    params: Seq[Value]
) {

  /** 相手が断ったことは、誤りの応答か、Java の直列化の例外が返ることで分かります。 */
  def refused: Boolean =
    code == Reply.Error.code || params.headOption.exists({
      case Value.Serialized(_) => true
      case _                   => false
    })
}

private[jade] object Command {
  def ok(value: Value): Command =
    Command(Reply.Ok.code, NodeId(-1), Seq(value))

  /** JADE の例外のクラス名と、理由です。 */
  def error(exception: ClassName, problem: String): Command =
    Command(
      Reply.Error.code,
      NodeId(-1),
      Seq(Value.Text(exception), Value.Text(problem))
    )
}
