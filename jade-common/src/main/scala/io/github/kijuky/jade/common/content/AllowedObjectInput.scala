package io.github.kijuky.jade.common.content

import java.io.ByteArrayInputStream
import java.io.InvalidClassException
import java.io.ObjectInputFilter
import java.io.ObjectInputStream
import java.io.ObjectStreamClass
import scala.util.Using

/** 許可したクラスだけを、オブジェクトに戻します。 */
private[content] final class AllowedObjectInput(
    bytes: Array[Byte],
    allowed: AllowedClasses
) extends ObjectInputStream(ByteArrayInputStream(bytes)) {
  setObjectInputFilter(info => {
    // 配列の要素には 1 バイトは要るので、これより長い配列は、書いてあるだけで中身がありません
    val sane =
      info.depth <= allowed.depth && info.arrayLength <= bytes.length
    if (sane) ObjectInputFilter.Status.UNDECIDED
    else ObjectInputFilter.Status.REJECTED
  })

  override protected def resolveClass(found: ObjectStreamClass): Class[?] =
    AllowedObjectInput
      .resolve(found.getName, allowed.named)
      .getOrElse(
        throw InvalidClassException(found.getName, "the class is not allowed")
      )

  override protected def resolveProxyClass(
      interfaces: Array[String]
  ): Class[?] =
    throw InvalidClassException("a proxy", "the class is not allowed")
}

private[content] object AllowedObjectInput {
  private val Primitives: Map[String, Class[?]] =
    Seq(
      classOf[Array[Boolean]],
      classOf[Array[Byte]],
      classOf[Array[Char]],
      classOf[Array[Double]],
      classOf[Array[Float]],
      classOf[Array[Int]],
      classOf[Array[Long]],
      classOf[Array[Short]]
    ).map(found => found.getName -> found).toMap

  def read(bytes: Array[Byte], allowed: AllowedClasses): AnyRef =
    Using.resource(AllowedObjectInput(bytes, allowed))(_.readObject())

  // 配列の名前は [Lexample.Note; や [[I の形です
  private def resolve(
      name: String,
      named: Map[String, Class[?]]
  ): Option[Class[?]] =
    named.get(name)
      .orElse(Primitives.get(name))
      .orElse(name match {
        case s"[L$element;" => named.get(element).map(_.arrayType)
        case s"[$element"   => resolve(element, named).map(_.arrayType)
        case _              => None
      })
}
