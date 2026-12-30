package io.github.kijuky.jade.common.df

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.ConversationId
import io.github.kijuky.jade.common.model.Performative

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentLinkedQueue
import scala.jdk.CollectionConverters.*

class DfStoreSuite extends munit.FunSuite {
  private val now = Instant.parse("2030-01-01T00:00:00Z")
  private given Clock = Clock.fixed(now, ZoneOffset.UTC)

  private val df = AgentId("df@net")
  private val warnings = ConcurrentLinkedQueue[String]()
  private def warn(message: String): Unit = {
    warnings.add(message)
    ()
  }

  private val directory =
    FunFixture[Path](
      _ => Files.createTempDirectory("df"),
      made => {
        Files.list(made).iterator.asScala.foreach(Files.delete)
        Files.delete(made)
      }
    )

  private def opened(file: Path): DfStore = {
    val store = DfStore(warn)
    store.persist(file)
    store
  }

  private def ask(store: DfStore, message: AclMessage): Seq[AclMessage] =
    store.answer(store.initial, df, message, 100).replies

  private def request(
      operation: Operation,
      description: AgentDescription
  ): AclMessage =
    DfCodec
      .message(df, operation, description)
      .copy(sender = Some(AgentId("client@net")))

  private def described(name: String, service: String) =
    AgentDescription(Some(AgentId(s"$name@net")), Seq(Service(service)))

  private def found(store: DfStore, service: String): Seq[AgentDescription] =
    ask(
      store,
      request(Operation.Search, AgentDescription(None, Seq(Service(service))))
    ).flatMap(reply => {
      DfCodec.readResult(reply.content).fold(sys.error, identity)
    })

  private def subscription(conversation: String) = {
    val action =
      "(action (agent-identifier :name df@net) (search (df-agent-description " +
        ":services (set (service-description :type weather)))))"
    AclMessage(
      Performative.Subscribe,
      Seq(df),
      s"((iota ?x (result $action ?x)))"
    ).copy(
      sender = Some(AgentId("watcher@net")),
      conversationId = ConversationId(conversation)
    )
  }

  directory.test("登録と解除を、次の DF が引き継ぐ")(made => {
    val file = made.resolve("df.log")
    val first = opened(file)
    val odd = described("a", "tab\tと\n改行と 100%")
    ask(first, request(Operation.Register, odd))
    ask(first, request(Operation.Register, described("b", "gone")))
    ask(first, request(Operation.Deregister, described("b", "gone")))

    val next = opened(file)
    assertEquals(found(next, odd.services.head.serviceType), Seq(odd))
    assertEquals(found(next, "gone"), Nil)
  })

  directory.test("購読を引き継ぎ、やめた購読には通知しない")(made => {
    val file = made.resolve("df.log")
    val first = opened(file)
    ask(first, subscription("kept"))
    ask(first, subscription("left"))
    ask(first, subscription("left").copy(performative = Performative.Cancel))

    val sunny = request(Operation.Register, described("sun", "weather"))
    val notices = ask(opened(file), sunny).drop(1)
    assertEquals(notices.map(_.conversationId), Seq(ConversationId("kept")))
    assertEquals(notices.flatMap(_.receivers.map(_.name)), Seq("watcher@net"))
  })

  directory.test("期限の切れた登録は戻さず、今ある登録を優先する")(made => {
    val file = made.resolve("df.log")
    val first = opened(file)
    val expired = now.minusSeconds(1)
    Seq(
      described("old", "x").copy(leaseTime = Some(expired)),
      described("a", "x"),
      described("b", "x")
    ).foreach(entry => ask(first, request(Operation.Register, entry)))

    val next = DfStore(warn)
    ask(next, request(Operation.Register, described("a", "y")))
    next.persist(file)
    assertEquals(found(next, "x"), Seq(described("b", "x")))
    assertEquals(found(opened(file), "y"), Seq(described("a", "y")))
  })

  directory.test("変化が増えると、今のものだけに書き直す")(made => {
    val file = made.resolve("df.log")
    val store = opened(file)
    (1 to 1500).foreach(count => {
      ask(store, request(Operation.Register, described("a", s"$count")))
      ask(store, request(Operation.Deregister, described("a", "")))
    })
    ask(store, request(Operation.Register, described("a", "last")))

    assert(Files.readAllLines(file).size < 1100)
    assertEquals(found(opened(file), "last"), Seq(described("a", "last")))
  })

  directory.test("残せない登録は断り、残せるようになれば受け付ける")(made => {
    val file = made.resolve("df.log")
    val store = opened(file)
    Files.delete(file)
    val entry = request(Operation.Register, described("a", "x"))

    val refused = ask(store, entry)
    assertEquals(refused.map(_.performative), Seq(Performative.Failure))
    assert(refused.head.content.contains("internal-error"))
    assertEquals(found(store, "x"), Nil)
    assert(!warnings.isEmpty)

    assertEquals(
      ask(store, entry).map(_.performative),
      Seq(Performative.Inform)
    )
    assertEquals(found(opened(file), "x"), Seq(described("a", "x")))
  })

  directory.test("DF のものではないファイルは、上書きしない")(made => {
    val file = Files.writeString(made.resolve("notes.txt"), "大切なメモ\n")
    intercept[IOException](opened(file))
    assertEquals(Files.readString(file), "大切なメモ\n")
  })
}
