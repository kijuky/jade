package io.github.kijuky.jade.common.content

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.Performative
import scodec.bits.ByteVector

import java.time.Instant

private case class Book(
    title: String,
    authors: Seq[String],
    price: Double,
    pages: Option[Int]
) derives Term
private case class Sell(item: Book, count: Int) derives Term
private case class Owns(owner: AgentId, item: Book) derives Statement
private case class Named(name: String) derives Statement
private case class Counted(count: Int) derives Statement
private case class Holds(shape: Shape) derives Statement
private case class Offer(item: Loud) derives Statement
private case class Loud(title: String, authors: Seq[String], pages: Option[Int])

private object Loud {
  given Term[Loud] = Term.renamed("BOOK", _.toUpperCase)
}

private case class Mixed(
    at: Instant,
    bytes: ByteVector,
    flag: Boolean,
    numbers: Set[Long],
    rate: BigDecimal
) derives Statement

private enum Shape derives Term {
  case Dot
  case Circle(radius: Int)
  case Pair(left: Shape, right: Shape)
}

class SlContentSuite extends munit.FunSuite {
  private val message = AclMessage(Performative.Inform)
  private val shop = AgentId("shop@test")
  private val book = Book("Agents 入門", Seq("a", "b"), 12.5, None)

  private def content[A: Statement](value: A): String =
    SlContent.write(message, "books", value).content

  private def read[A: Statement](content: String): Either[String, A] =
    SlContent.read[A](message.copy(content = content))

  test("依頼を書いて読む。無い項目は書かない") {
    val request = Action(shop, Sell(book, 2))
    val written = SlContent.write(message, "books", request)

    assertEquals(
      written.content,
      "((action (agent-identifier :name shop@test) " +
        "(Sell :item (Book :title \"Agents 入門\" :authors (sequence a b) :price 12.5) :count 2)))"
    )
    assertEquals(
      (written.language, written.ontology),
      ("fipa-sl", "books")
    )
    assertEquals(SlContent.read[Action[Sell]](written), Right(request))
  }

  test("述語と、依頼の応答を書いて読む") {
    val owns = Owns(shop, book)
    val result = Result(Action(shop, Sell(book, 1)), 25L)
    val done = Done(Action(shop, Sell(book, 1)))
    val equals = Equals(SlText("(iota ?x (Price ?x))"), 3)

    assertEquals(read[Owns](content(owns)), Right(owns))
    assertEquals(read[Result[Sell, Long]](content(result)), Right(result))
    assertEquals(read[Done[Sell]](content(done)), Right(done))
    assertEquals(content(equals), "((= (iota ?x (Price ?x)) 3))")
    assertEquals(read[Equals[SlText, Int]](content(equals)), Right(equals))
  }

  test("enum は、どの case かを名前で見分ける") {
    val shapes =
      Seq(Shape.Dot, Shape.Circle(1), Shape.Pair(Shape.Dot, Shape.Circle(2)))

    shapes.foreach(shape => {
      val value = Holds(shape)
      assertEquals(read[Holds](content(value)), Right(value))
    })
    assertEquals(
      content(Holds(Shape.Pair(Shape.Dot, Shape.Circle(2)))),
      "((Holds (Pair :left (Dot) :right (Circle :radius 2))))"
    )
  }

  test("ほかの意味に読まれる文字列は、引用符で囲む") {
    Seq("true", "?x", ":a", "1", "+1", "", "a b", "say \"hi\"", "日本").foreach(
      text => {
        val written = content(Named(text))
        assert(written.contains("\""), written)
        assertEquals(read[Named](written), Right(Named(text)))
      }
    )
    // 引用符で囲んだ数は、数ではなく文字列です
    assert(read[Counted]("((Counted \"1\"))").isLeft)
  }

  test("日時、バイト列、真偽値、集合を書いて読む") {
    val value =
      Mixed(
        Instant.parse("2026-12-30T12:34:56.789Z"),
        ByteVector(1, 2, 3),
        true,
        Set(1L, 2L),
        BigDecimal("0.1")
      )

    assertEquals(
      content(value),
      "((Mixed 20261230T123456789Z #4\"AQID true (set 1 2) 0.1))"
    )
    assertEquals(read[Mixed](content(value)), Right(value))
  }

  test("名前を変え、順番や大文字と小文字が違っても読む") {
    val expected = Offer(Loud("t", Nil, Some(3)))

    assertEquals(
      content(expected),
      "((Offer (BOOK :TITLE t :AUTHORS (sequence) :PAGES 3)))"
    )
    // JADE は、空の並びを書きません
    assertEquals(
      read[Offer]("((offer (book :pages 3 :Title t)))"),
      Right(expected)
    )
  }

  test("読めないときは、理由を返す") {
    assertEquals(
      read[Holds]("((Holds (Star)))"),
      Left("unknown: (Star)")
    )
    assertEquals(
      read[Counted]("((Counted many))"),
      Left("not an integer: many")
    )
    assertEquals(read[Counted]("((Named 1))"), Left("not a Counted: (Named 1)"))
    assertEquals(
      read[Action[Sell]](
        "((action (agent-identifier :name a) (Sell :count 1)))"
      ),
      Left("Sell has no item")
    )
  }
}
