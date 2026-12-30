package io.github.kijuky.jade.content

import io.github.kijuky.jade.common.content.Action
import io.github.kijuky.jade.common.content.Result
import io.github.kijuky.jade.common.content.SlContent
import io.github.kijuky.jade.common.content.Statement
import io.github.kijuky.jade.common.content.Term
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.Performative
import io.github.kijuky.jade.common.model.TransportAddress
import jade.content.abs.AbsAgentAction
import jade.content.abs.AbsAggregate
import jade.content.abs.AbsConcept
import jade.content.abs.AbsContentElement
import jade.content.abs.AbsObject
import jade.content.abs.AbsPredicate
import jade.content.abs.AbsPrimitive
import jade.content.lang.sl.SLCodec
import jade.content.onto.BasicOntology
import jade.content.onto.Ontology
import jade.content.schema.AgentActionSchema
import jade.content.schema.ConceptSchema
import jade.content.schema.ObjectSchema
import jade.content.schema.PredicateSchema
import jade.content.schema.PrimitiveSchema
import jade.core.AID

// JADE のオントロジーの名前は、大文字で書くことが多いです
private case class Book(
    title: String,
    authors: Seq[String],
    price: Double,
    pages: Option[Int]
)

private object Book {
  given Term[Book] = Term.renamed("BOOK", identity)
}

private case class Sell(item: Book, gift: Boolean)

private object Sell {
  given Term[Sell] = Term.renamed("SELL", identity)
}

private case class Owns(owner: AgentId, item: Book)

private object Owns {
  given Statement[Owns] = Statement.renamed("OWNS")
}

private object JadeBooks
    extends Ontology("books", BasicOntology.getInstance()) {
  private def primitive(name: String): PrimitiveSchema =
    getSchema(name).asInstanceOf[PrimitiveSchema]

  private val book = ConceptSchema("BOOK")
  book.add("title", primitive(BasicOntology.STRING))
  book.add(
    "authors",
    primitive(BasicOntology.STRING),
    0,
    ObjectSchema.UNLIMITED
  )
  book.add("price", primitive(BasicOntology.FLOAT))
  book.add("pages", primitive(BasicOntology.INTEGER), ObjectSchema.OPTIONAL)
  add(book)

  private val sell = AgentActionSchema("SELL")
  sell.add("item", book)
  sell.add("gift", primitive(BasicOntology.BOOLEAN))
  add(sell)

  private val owns = PredicateSchema("OWNS")
  owns.add("owner", getSchema(BasicOntology.AID).asInstanceOf[ConceptSchema])
  owns.add("item", book)
  add(owns)
}

/** `Term` と `Statement` で書いた内容を、同じ形のオントロジーを登録した JADE の `SLCodec` と読み書きし合います。 */
class OntologySuite extends munit.FunSuite {
  private val codec = SLCodec()
  private val shop = AID("shop@test", AID.ISGUID)
  shop.addAddresses("http://127.0.0.1:7778/acc")
  private val shopId =
    AgentId(
      "shop@test",
      Seq(TransportAddress("http://127.0.0.1:7778/acc"))
    )

  private val book = Book("Agents 入門", Seq("山田", "b c"), 12.5, Some(300))

  private def jadeBook: AbsConcept = {
    val authors = AbsAggregate(BasicOntology.SEQUENCE)
    book.authors.foreach(author => {
      authors.add(AbsPrimitive.wrap(author))
    })
    val made = AbsConcept("BOOK")
    made.set("title", book.title)
    made.set("authors", authors)
    made.set("price", book.price.toFloat)
    made.set("pages", 300)
    made
  }

  private def jadeAction: AbsAgentAction = {
    val sell = AbsAgentAction("SELL")
    sell.set("item", jadeBook)
    sell.set("gift", true)
    val action = AbsAgentAction(BasicOntology.ACTION)
    action.set(
      BasicOntology.ACTION_ACTOR,
      BasicOntology.getInstance().fromObject(shop)
    )
    action.set(BasicOntology.ACTION_ACTION, sell)
    action
  }

  private def written[A: Statement](value: A): String =
    SlContent
      .write(AclMessage(Performative.Request), "books", value)
      .content

  // JADE の ContentManager と同じく、スキーマどおりかを確かめます
  private def check(content: AbsObject): Unit = {
    JadeBooks.getSchema(content.getTypeName).validate(content, JadeBooks)
  }

  /** JADE が `content` を書いて、こちらが読みます。 */
  private def fromJade[A: Statement](
      content: AbsContentElement
  ): Either[String, A] = {
    check(content)
    SlContent.read[A](
      AclMessage(Performative.Request)
        .copy(content = codec.encode(JadeBooks, content))
    )
  }

  /** こちらが書いたものを、JADE が読みます。 */
  private def toJade[A: Statement](value: A): AbsObject = {
    val read = codec.decode(JadeBooks, written(value))
    check(read)
    read
  }

  test("依頼を、どちらが書いても読める") {
    val request = Action(shopId, Sell(book, true))

    assertEquals(toJade(request).toString, jadeAction.toString)
    assertEquals(fromJade[Action[Sell]](jadeAction), Right(request))
  }

  test("述語を、どちらが書いても読める") {
    val owns = AbsPredicate("OWNS")
    owns.set("owner", BasicOntology.getInstance().fromObject(shop))
    owns.set("item", jadeBook)

    assertEquals(toJade(Owns(shopId, book)).toString, owns.toString)
    assertEquals(fromJade[Owns](owns), Right(Owns(shopId, book)))
  }

  test("結果を、どちらが書いても読める") {
    val result = AbsPredicate(BasicOntology.RESULT)
    result.set(BasicOntology.RESULT_ACTION, jadeAction)
    result.set(BasicOntology.RESULT_VALUE, jadeBook)
    val expected = Result(Action(shopId, Sell(book, true)), book)

    assertEquals(toJade(expected).toString, result.toString)
    assertEquals(fromJade[Result[Sell, Book]](result), Right(expected))
  }
}
