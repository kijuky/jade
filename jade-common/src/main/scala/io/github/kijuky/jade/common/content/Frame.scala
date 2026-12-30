package io.github.kijuky.jade.common.content

import scala.compiletime.constValue
import scala.compiletime.constValueTuple
import scala.compiletime.erasedValue
import scala.compiletime.summonInline
import scala.deriving.Mirror

/** case class や enum の形です。`derives` で作るためのもので、直接は使いません。 */
sealed trait Frame[A] {
  def renamed(name: String): Frame[A]
}

object Frame {
  private[content] final class Record[A](
      val name: String,
      val labels: Seq[String],
      // 自分自身を含む型のために、使うときまで作りません
      val terms: () => Seq[Term[?]],
      val make: Product => A
  ) extends Frame[A] {
    override def renamed(name: String): Frame[A] =
      Record(name, labels, terms, make)
  }

  private[content] final class Choice[A](
      val ordinal: A => Int,
      val cases: () => Seq[Frame[?]]
  ) extends Frame[A] {
    override def renamed(name: String): Frame[A] = this
  }

  def record[A](
      name: String,
      labels: Seq[String],
      terms: () => Seq[Term[?]],
      make: Product => A
  ): Frame[A] =
    Record(name, labels, terms, make)

  def choice[A](ordinal: A => Int, cases: () => Seq[Frame[?]]): Frame[A] =
    Choice(ordinal, cases)

  inline def of[A](using mirror: Mirror.Of[A]): Frame[A] =
    inline mirror match {
      case product: Mirror.ProductOf[A] =>
        record(
          constValue[product.MirroredLabel],
          constValueTuple[product.MirroredElemLabels].toList
            .map(_.toString),
          () => terms[product.MirroredElemTypes],
          product.fromProduct
        )
      case sum: Mirror.SumOf[A] =>
        choice(sum.ordinal, () => cases[sum.MirroredElemTypes])
    }

  inline def terms[T <: Tuple]: List[Term[?]] =
    inline erasedValue[T] match {
      case _: EmptyTuple     => Nil
      case _: (head *: tail) => summonInline[Term[head]] :: terms[tail]
    }

  inline def cases[T <: Tuple]: List[Frame[?]] =
    inline erasedValue[T] match {
      case _: EmptyTuple     => Nil
      case _: (head *: tail) =>
        of[head](using summonInline[Mirror.Of[head]]) :: cases[tail]
    }
}
