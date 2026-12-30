package io.github.kijuky.jade.common.content

import io.github.kijuky.jade.common.acl.AgentIdentifier
import io.github.kijuky.jade.common.acl.Expression
import io.github.kijuky.jade.common.acl.FipaDate
import io.github.kijuky.jade.common.model.AgentId
import scodec.bits.ByteVector

import java.time.Instant
import java.util.Base64
import scala.deriving.Mirror
import scala.util.Try

/** Scala の値と、FIPA-SL の項（term）を対応させます。JADE の Concept と AgentAction のスキーマにあたります。
  *
  * case class に `derives Term` と書くと、`(クラス名 :項目名 値 ...)` の形になります。`enum` は、どれかの case の形になります。
  * 名前が違うときは [[Term.renamed]] を使います。名前の大文字と小文字は、JADE と同じく区別しません。
  */
final class Term[A] private[content] (
    // None は、項目を書かないことを表します
    private[content] val write: A => Option[Expression],
    private[content] val read: Expression => Either[String, A],
    // 項目が書かれていないときの値です
    private[content] val absent: Option[A]
) {

  /** 別の型の値として読み書きします。`Left` は、読めない理由です。 */
  def imap[B](to: A => Either[String, B])(from: B => A): Term[B] =
    new Term(
      value => write(from(value)),
      read(_).flatMap(to),
      absent.flatMap(to(_).toOption)
    )
}

object Term {

  /** case class や enum から作ります。`derives Term` が使います。 */
  inline def derived[A](using mirror: Mirror.Of[A]): Term[A] =
    Frames.term(Frame.of[A], identity)

  /** フレームの名前を `name` に、項目の名前を `slot` で変えて作ります。JADE のオントロジーの定数と、クラスの名前が違うときに使います。 */
  inline def renamed[A](name: String, slot: String => String)(using
      mirror: Mirror.ProductOf[A]
  ): Term[A] =
    Frames.term(Frame.of[A].renamed(name), slot)

  /** 値を必ず書く項を作ります。 */
  private[content] def always[A](write: A => Expression)(
      read: Expression => Either[String, A]
  ): Term[A] =
    new Term(value => Some(write(value)), read, None)

  // 引用符の無いものだけを、数や真偽値として読みます
  private def token[A](what: String)(read: String => Option[A]): Term[A] =
    always[A](value => Expression.Verbatim(value.toString))({
      case Expression.Atom(raw) => read(raw).toRight(s"not $what: $raw")
      case other                => Left(s"not $what: ${other.echo}")
    })

  given Term[String] =
    always(Words.write)({
      case Expression.Group(_) => Left("not a string")
      case found               => Right(found.text)
    })

  given Term[Int] = token("an integer")(_.toIntOption)

  given Term[Long] = token("an integer")(_.toLongOption)

  given Term[Float] = token("a number")(_.toFloatOption)

  given Term[Double] = token("a number")(_.toDoubleOption)

  given Term[BigDecimal] =
    token("a number")(raw => Try(BigDecimal(raw)).toOption)

  given Term[Boolean] =
    token("a boolean")(raw => raw.toLowerCase.toBooleanOption)

  given Term[Instant] =
    always[Instant](at => Expression.Verbatim(FipaDate.write(at)))(found => {
      FipaDate.read(found.text).toRight(s"not a date: ${found.echo}")
    })

  given Term[ByteVector] =
    always[ByteVector](bytes => {
      val encoded = bytes.toBase64
      Expression.Verbatim(s"#${encoded.length}\"$encoded")
    })(found => {
      Try(ByteVector(Base64.getMimeDecoder.decode(found.text)))
        .toOption
        .toRight("not base64")
    })

  given Term[AgentId] =
    always(AgentIdentifier.write)(found => {
      AgentIdentifier.read(found).toRight("not an agent-identifier")
    })

  given Term[SlText] =
    always[SlText](value => Expression.Verbatim(value.source))(found => {
      Right(SlText(found.echo))
    })

  /** `None` なら、項目を書きません。 */
  given [A](using of: Term[A]): Term[Option[A]] =
    new Term(_.flatMap(of.write), of.read(_).map(Option.apply), Some(None))

  /** `(sequence 値 ...)` です。空なら、JADE と同じく、書かれていなくても読めます。 */
  given [A](using of: Term[A]): Term[Seq[A]] =
    aggregate("sequence", _.toSeq)

  /** `(set 値 ...)` です。 */
  given [A](using of: Term[A]): Term[Set[A]] =
    aggregate("set", _.toSet)

  private def aggregate[A, C <: Iterable[A]](name: String, from: Seq[A] => C)(
      using of: Term[A]
  ): Term[C] =
    new Term[C](
      values => Some(Expression.list(name, values.flatMap(of.write).toSeq)),
      {
        case Expression.Group(Expression.Atom("sequence" | "set") +: items) =>
          Frames.all(items.map(of.read)).map(from)
        case other => Left(s"not a $name: ${other.echo}")
      },
      Some(from(Nil))
    )
}

/** そのままの FIPA-SL の式です。型の決まらない項や、変数を含む式（`(iota ?x (price ?x))` など）に使います。
  *
  * 書くときは、何も確かめません。文字列は、自分で引用符で囲んでください。
  */
final case class SlText(source: String)
