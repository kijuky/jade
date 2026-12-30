package io.github.kijuky.jade.common.content

import io.github.kijuky.jade.common.acl.Expression

import scala.deriving.Mirror

/** Scala の値と、メッセージの内容にできる FIPA-SL の式を対応させます。JADE の Predicate のスキーマにあたります。
  *
  * case class に `derives Statement` と書くと、`(クラス名 値 ...)` の形の述語になります。
  * 依頼は [[Action]]、その応答は [[Done]] と [[Result]] です。
  */
final class Statement[A] private[content] (
    private[content] val write: A => Expression,
    private[content] val read: Expression => Either[String, A]
)

object Statement {

  /** case class や enum から作ります。`derives Statement` が使います。 */
  inline def derived[A](using mirror: Mirror.Of[A]): Statement[A] =
    Frames.predicate(Frame.of[A])

  /** 述語の名前を `name` に変えて作ります。 */
  inline def renamed[A](
      name: String
  )(using mirror: Mirror.ProductOf[A]): Statement[A] =
    Frames.predicate(Frame.of[A].renamed(name))

  /** そのままの式です。`(not (raining))` や `((iota ?x (price ?x)))` のような、型の決まらない内容に使います。 */
  given Statement[SlText] =
    of(summon[Term[SlText]])

  // 項の読み書きを、そのまま内容にも使います
  private[content] def of[A](term: Term[A]): Statement[A] =
    new Statement(
      value => term.write(value).getOrElse(Expression.Group(Nil)),
      term.read
    )
}
