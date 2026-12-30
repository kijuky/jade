package io.github.kijuky.jade.common.delivery

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.LocalName
import io.github.kijuky.jade.common.model.Performative
import io.github.kijuky.jade.common.runtime.TestEngine
import scodec.bits.ByteVector

import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import scala.jdk.CollectionConverters.*

class KeptMessagesSuite extends munit.FunSuite {
  private val now = AtomicReference(Instant.parse("2030-01-01T00:00:00Z"))
  private given Clock =
    new Clock {
      def instant(): Instant = now.get()
      def getZone: ZoneId = ZoneOffset.UTC
      override def withZone(zone: ZoneId): Clock = this
    }

  private val long = Duration.ofDays(1)
  private val late = AgentId("late@net")
  private val sent = LinkedBlockingQueue[(AclMessage, AgentId)]()

  private def message(content: String): AclMessage =
    AclMessage(Performative.Inform, Seq(late), content)
      .copy(sender = Some(AgentId("sender@net")))

  private def started(
      file: Path,
      every: Duration,
      retention: Retention
  ): KeptMessages = {
    sent.clear()
    val kept = KeptMessages(TestEngine)
    kept.start(
      file,
      every,
      _ => retention,
      (found, to) => sent.put(found -> to)
    )
    kept
  }

  private def file: Path = Files.createTempDirectory("kept").resolve("messages")

  private def contents: Seq[String] =
    sent.asScala.toSeq.map((found, _) => found.content)

  test("始めるまでと、残さないと決めたものは、残さない") {
    assert(!KeptMessages(TestEngine).keep(message("x"), late))
    assert(!started(file, long, Retention.Discard).keep(message("x"), late))
  }

  test("宛先のエージェントが起動すると、残した順に送り直す") {
    val kept = started(file, long, Retention.Forever)
    Seq("1", "2").foreach(text => assert(kept.keep(message(text), late)))
    assert(kept.keep(message("other"), AgentId("other@net")))
    kept.flush(LocalName("LATE"))
    assertEquals(contents, Seq("1", "2"))
    kept.flush(LocalName("late"))
    assertEquals(sent.size, 2)
  }

  test("バイト列も保って、起動し直した後に、間を空けて送り直す") {
    val at = file
    val bytes = ByteVector(0, -1, 10)
    val first = started(at, long, Retention.Within(long))
    first.keep(message("").copy(byteContent = Some(bytes)), late)
    first.keep(message("gone"), AgentId("other@net"))
    first.flush(LocalName("other"))
    first.close()

    val next = started(at, Duration.ofMillis(20), Retention.Within(long))
    val (found, to) = sent.poll(10, TimeUnit.SECONDS)
    next.close()
    assertEquals(found.byteContent, Some(bytes))
    assertEquals(to, late)
    assert(sent.isEmpty)
    assertEquals(started(at, long, Retention.Forever).keep(found, late), true)
  }

  test("送り直しても、最初に残したときの期限のまま") {
    val kept =
      started(file, long, Retention.Within(Duration.ofMinutes(10)))
    kept.keep(message("x"), late)
    now.updateAndGet(_.plusSeconds(540))
    kept.flush(LocalName("late"))
    assert(kept.keep(sent.take().head, late))
    now.updateAndGet(_.plusSeconds(120))
    kept.flush(LocalName("late"))
    assert(!kept.keep(sent.take().head, late))
  }

  test("送信者が書いた期限で、長く残させない") {
    val kept =
      started(file, long, Retention.Within(Duration.ofMinutes(10)))
    val forged =
      message("x").copy(userParameters = Map(KeptMessages.DueDate -> "-1"))
    kept.keep(forged, late)
    kept.flush(LocalName("late"))
    val until =
      sent.take().head.userParameters.get(KeptMessages.DueDate)
    assertEquals(
      until.map(_.toLong),
      Some(now.get().plusSeconds(600).toEpochMilli)
    )
  }

  test("届かなくても通知しないものは、残さない") {
    val kept = started(file, long, Retention.Forever)
    val quiet = Map(DeliveryFailure.IgnoreFailure -> "true")
    assert(!kept.keep(message("x").copy(userParameters = quiet), late))
    assert(!kept.keep(message("x").copy(sender = None), late))
  }

  test("残せなければ、残していないと答える") {
    val at = file
    val kept = started(at, long, Retention.Forever)
    Files.delete(at)
    assert(!kept.keep(message("x"), late))
    assert(kept.keep(message("x"), late))
  }
}
