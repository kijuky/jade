package io.github.kijuky.jade.common.content

import io.github.kijuky.jade.common.acl.Expression
import io.github.kijuky.jade.common.model.AgentId

/** `actor` がする操作です。`(action 相手 (操作 ...))` の形で、REQUEST の内容にします。 */
final case class Action[A](actor: AgentId, act: A)

object Action {
  given [A: Term]: Term[Action[A]] =
    Ordered.pair("action")(Action.apply[A])(action => {
      (action.actor, action.act)
    })

  given [A: Term]: Statement[Action[A]] =
    Statement.of(summon[Term[Action[A]]])
}

/** 操作が終わりました。`(done (action ...))` の形で、INFORM の内容にします。 */
final case class Done[A](action: Action[A])

object Done {
  given [A: Term]: Statement[Done[A]] =
    Statement.of(
      Term.always[Done[A]](done => {
        Expression.list("done", Ordered.write(done.action))
      })(found => {
        Ordered
          .items("done", found)
          .flatMap(items => Ordered.at[Action[A]](items, 0))
          .map(Done.apply)
      })
    )
}

/** 操作が終わり、結果が出ました。`(result (action ...) 値)` の形で、INFORM の内容にします。 */
final case class Result[A, B](action: Action[A], value: B)

object Result {
  given [A: Term, B: Term]: Statement[Result[A, B]] =
    Statement.of(
      Ordered.pair("result")(Result.apply[A, B])(result => {
        (result.action, result.value)
      })
    )
}

/** 2 つの項が等しいことです。`(= 式 値)` の形で、QUERY_REF の答えの INFORM の内容にします。 */
final case class Equals[A, B](left: A, right: B)

object Equals {
  given [A: Term, B: Term]: Statement[Equals[A, B]] =
    Statement.of(
      Ordered.pair("=")(Equals.apply[A, B])(equals => {
        (equals.left, equals.right)
      })
    )
}

/** 決まった名前と、並んだ項だけの形です。 */
private[content] object Ordered {
  def pair[A: Term, B: Term, C](
      name: String
  )(make: (A, B) => C)(take: C => (A, B)): Term[C] =
    Term.always[C](value => {
      val (first, second) = take(value)
      Expression.list(name, write(first) ++ write(second))
    })(found => {
      for {
        items <- items(name, found)
        first <- at[A](items, 0)
        second <- at[B](items, 1)
      } yield make(first, second)
    })

  def write[A](value: A)(using term: Term[A]): Seq[Expression] =
    term.write(value).toSeq

  def items(
      name: String,
      found: Expression
  ): Either[String, Seq[Expression]] =
    found match {
      case Expression.Group(Expression.Atom(head) +: items)
          if head.equalsIgnoreCase(name) =>
        Right(items)
      case other => Left(s"not a $name: ${other.echo}")
    }

  def at[A](items: Seq[Expression], n: Int)(using
      term: Term[A]
  ): Either[String, A] =
    items.lift(n).toRight("too few terms").flatMap(term.read)
}
