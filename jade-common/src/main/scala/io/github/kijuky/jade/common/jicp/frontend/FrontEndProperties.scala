package io.github.kijuky.jade.common.jicp.frontend

import java.nio.charset.StandardCharsets
import scala.PartialFunction

/** BackEnd の作成の依頼と応答に入る、`名前=値#名前=値` の形の項目です。 */
private[jade] object FrontEndProperties {

  def read(data: Array[Byte]): Map[String, String] =
    String(data, StandardCharsets.ISO_8859_1)
      .split('#')
      .toSeq
      .flatMap(entry => {
        PartialFunction.condOpt(entry.split("=", 2)) { case Array(key, value) =>
          key -> value
        }
      })
      .toMap

  def write(properties: Seq[(String, String)]): Array[Byte] =
    properties
      .map((key, value) => s"$key=$value")
      .mkString("#")
      .getBytes(StandardCharsets.ISO_8859_1)
}
