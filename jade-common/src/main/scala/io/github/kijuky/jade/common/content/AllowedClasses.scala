package io.github.kijuky.jade.common.content

import java.lang.Boolean as JBoolean
import java.lang.Byte as JByte
import java.lang.Character as JCharacter
import java.lang.Double as JDouble
import java.lang.Float as JFloat
import java.lang.Integer as JInteger
import java.lang.Long as JLong
import java.lang.Short as JShort

/** [[JavaContent.read]] で、オブジェクトに戻してよいクラスです。
  *
  * 文字列、数値、真偽値と、許可したクラスの配列は、いつも戻せます。許可したクラスの親クラスは、その一部として戻せます。
  * `java.util.ArrayList` のような入れ物は、中身のクラスとは別に許可します。
  *
  * @param classes 許可したクラスです
  * @param depth 入れ子の深さの上限です。深い入れ子は、わずかなバイト列で長い計算をさせられます
  */
final class AllowedClasses private (
    private[content] val classes: Set[Class[?]],
    private[content] val depth: Int
) {

  /** 名前から、戻してよいクラスを引きます。名前でクラスを探すことはしないので、許可していないクラスはロードも初期化もしません。 */
  private[content] val named: Map[String, Class[?]] =
    (classes ++ AllowedClasses.Basic)
      .flatMap(AllowedClasses.lineage)
      .map(found => found.getName -> found)
      .toMap

  /** 入れ子の深さの上限を変えます。 */
  def nesting(depth: Int): AllowedClasses =
    new AllowedClasses(classes, depth)
}

object AllowedClasses {
  private val DefaultDepth = 20

  // 文字列は、クラスの名前を付けずに書かれます
  private val Basic: Set[Class[?]] =
    Set(
      classOf[JBoolean],
      classOf[JByte],
      classOf[JCharacter],
      classOf[JDouble],
      classOf[JFloat],
      classOf[JInteger],
      classOf[JLong],
      classOf[JShort],
      classOf[String]
    )

  /** 入れ子は 20 段までです。 */
  def apply(classes: Class[?]*): AllowedClasses =
    new AllowedClasses(classes.toSet, DefaultDepth)

  private def lineage(found: Class[?]): Seq[Class[?]] =
    Seq.unfold(Option[Class[?]](found))(
      _.map(current => (current, Option(current.getSuperclass)))
    )
}
