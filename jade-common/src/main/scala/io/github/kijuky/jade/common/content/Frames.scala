package io.github.kijuky.jade.common.content

import io.github.kijuky.jade.common.acl.Expression

/** [[Frame]] の形の読み書きです。`derives` で作ったものが使います。 */
object Frames {

  /** 項です。項目を、名前を付けて書きます。 */
  def term[A](frame: Frame[A], slot: String => String): Term[A] = {
    val shape = Shape(frame, slot, true)
    Term.always(shape.write)(shape.read)
  }

  /** 述語です。項目を、名前を付けずに、並べて書きます。 */
  def predicate[A](frame: Frame[A]): Statement[A] = {
    val shape = Shape(frame, identity, false)
    new Statement(shape.write, shape.read)
  }

  /** 全部が読めれば、その値です。 */
  private[content] def all[A](
      found: Seq[Either[String, A]]
  ): Either[String, Seq[A]] =
    found.collectFirst({ case Left(problem) => Left(problem) })
      .getOrElse(Right(found.flatMap(_.toOption)))

  /** @param named 項目に名前を付けて書くなら `true` です。読むときは、どちらでも読めます */
  private final class Shape[A](
      frame: Frame[A],
      slot: String => String,
      named: Boolean
  ) {

    def write(value: A): Expression =
      frame match {
        case record: Frame.Record[A] => writeRecord(record, value)
        case choice: Frame.Choice[A] =>
          // 何番目の case かは、値から決まります
          val found = choice.cases()(choice.ordinal(value))
          Shape(found.asInstanceOf[Frame[A]], slot, named).write(value)
      }

    private def writeRecord(
        record: Frame.Record[A],
        value: A
    ): Expression = {
      val values = value.asInstanceOf[Product].productIterator.toSeq
      val items =
        record.labels
          .zip(record.terms())
          .zip(values)
          .flatMap({ case ((label, term), value) =>
            term.asInstanceOf[Term[Any]].write(value).map(label -> _)
          })
      if (items.isEmpty && !named) Expression.Atom(record.name)
      else if (named)
        Expression.list(
          record.name,
          Expression.slots(
            items.map((label, item) => s":${slot(label)}" -> item)
          )
        )
      else Expression.list(record.name, items.map((_, item) => item))
    }

    def read(expression: Expression): Either[String, A] =
      frame match {
        case record: Frame.Record[A] => readRecord(record, expression)
        case choice: Frame.Choice[A] =>
          val shapes =
            choice.cases().map(found => {
              Shape(found.asInstanceOf[Frame[A]], slot, named)
            })
          shapes
            .find(_.accepts(expression))
            .toRight(s"unknown: ${expression.echo}")
            .flatMap(_.read(expression))
      }

    private def accepts(expression: Expression): Boolean =
      frame match {
        case record: Frame.Record[A] => items(record, expression).nonEmpty
        case choice: Frame.Choice[A] =>
          choice.cases().exists(found => {
            Shape(found.asInstanceOf[Frame[A]], slot, named)
              .accepts(expression)
          })
      }

    private def items(
        record: Frame.Record[A],
        expression: Expression
    ): Option[Seq[Expression]] =
      expression match {
        case Expression.Group(head +: items)
            if head.text.equalsIgnoreCase(record.name) =>
          Some(items)
        case Expression.Atom(name) if name.equalsIgnoreCase(record.name) =>
          Some(Nil)
        case _ => None
      }

    private def readRecord(
        record: Frame.Record[A],
        expression: Expression
    ): Either[String, A] =
      items(record, expression)
        .toRight(s"not a ${record.name}: ${expression.echo}")
        .flatMap(items => {
          val terms = record.terms()
          val found = values(record.labels, items)
          all(record.labels.zip(terms).map((label, term) => {
            found
              .get(label)
              .fold(term.absent.toRight(s"${record.name} has no $label"))(
                term.read
              )
          }))
        })
        .map(values => record.make(Tuple.fromArray(values.toArray[Any])))

    // 名前が付いていなければ、並んだ順です
    private def values(
        labels: Seq[String],
        items: Seq[Expression]
    ): Map[String, Expression] =
      items.headOption match {
        case Some(Expression.Atom(raw)) if raw.startsWith(":") =>
          val byName =
            Expression
              .pairs(items)
              .map((name, value) => name.drop(1).toLowerCase -> value)
              .toMap
          labels
            .flatMap(label => {
              byName.get(slot(label).toLowerCase).map(label -> _)
            })
            .toMap
        case _ => labels.zip(items).toMap
      }
  }
}
