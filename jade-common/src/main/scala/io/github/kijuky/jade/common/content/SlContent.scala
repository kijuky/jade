package io.github.kijuky.jade.common.content

import io.github.kijuky.jade.common.acl.Expression
import io.github.kijuky.jade.common.model.AclMessage

/** 型の付いた値を、FIPA-SL の文字列でメッセージの内容にします。JADE の ContentManager と SLCodec にあたります。
  *
  * 値と式の対応は、[[Term]] と [[Statement]] で決めます。同じ形のオントロジーを登録した JADE のエージェントと、送り合えます。
  */
object SlContent {

  /** `language` に書く名前です。 */
  val Language: String = "fipa-sl"

  /** `value` を内容にして、`language` と `ontology` を書きます。 */
  def write[A](message: AclMessage, ontology: String, value: A)(using
      statement: Statement[A]
  ): AclMessage =
    message.copy(
      content = Expression.Group(Seq(statement.write(value))).render,
      byteContent = None,
      language = Language,
      ontology = ontology
    )

  /** 内容の、最初の式を読みます。読めなければ、理由を返します。NOT_UNDERSTOOD で返信するときに使えます。 */
  def read[A: Statement](message: AclMessage): Either[String, A] =
    readAll[A](message)
      .flatMap(_.headOption.toRight("the content is empty"))

  /** 内容に並んだ式を、すべて読みます。 */
  def readAll[A](message: AclMessage)(using
      statement: Statement[A]
  ): Either[String, Seq[A]] =
    Expression
      .parse(message.content)
      .flatMap({
        case Expression.Group(items) => Frames.all(items.map(statement.read))
        case other                   => Left(s"not a content: ${other.echo}")
      })
}
