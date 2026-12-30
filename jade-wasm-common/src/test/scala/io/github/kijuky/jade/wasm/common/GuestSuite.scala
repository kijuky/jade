package io.github.kijuky.jade.wasm.common

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.Performative
import io.github.kijuky.jade.common.model.TransportAddress
import io.github.kijuky.jade.wasm.common.runtime.EndiveRuntime
import scodec.bits.ByteVector

import java.time.Clock
import scala.concurrent.duration.*
import scala.util.Using

/** モジュールとホストの間のプロトコルと、制限です。 */
class GuestSuite extends munit.FunSuite {
  private given Clock = Clock.systemUTC()

  private val id =
    AgentId("counter@jade", Seq(TransportAddress("http://127.0.0.1/acc")))
  private val limits =
    Limits.standard.copy(step = 500.millis, memoryPages = 8)

  private val reach = Reach(id, Counter.permissions, _ => Nil)

  private def load(limits: Limits): Either[String, Guest] =
    Guest.load(
      EndiveRuntime,
      Counter.code.bytes,
      reach,
      limits
    )

  private def started(count: String): Guest = {
    val guest = load(limits).fold(fail(_), identity)
    val arguments = ByteVector.view(count.getBytes)
    assertEquals(guest.start(arguments), Right(Step.empty))
    guest
  }

  private def request(content: String): AclMessage =
    AclMessage(Performative.Request, Seq(id), content)
      .copy(sender = Some(AgentId("asker@jade")))

  private def contents(result: Either[String, Step]): Seq[String] =
    result.fold(fail(_), _.sent.map(_.content))

  test("受け取ったメッセージに答え、状態を持ち続ける") {
    val guest = started("40")
    assertEquals(contents(guest.receive(request("add"))), Seq("count 41"))
    assertEquals(contents(guest.receive(request("add"))), Seq("count 42"))
  }

  test("取り出した状態から、別のインスタンスで続きを動かせる") {
    val before = started("7")
    before.receive(request("add"))
    val data = before.save().fold(fail(_), identity)
    val after = load(limits).fold(fail(_), identity)
    assert(after.resume(data).isRight)
    assertEquals(contents(after.receive(request("add"))), Seq("count 9"))
    // 取り出しても、元は止まりません
    assertEquals(contents(before.receive(request("add"))), Seq("count 9"))
  }

  test("自分の名前とアドレスを知り、行き先を伝える") {
    val guest = started("")
    assertEquals(
      contents(guest.receive(request("where"))),
      Seq(
        "here 0 (agent-identifier :name counter@jade :addresses (sequence http://127.0.0.1/acc))"
      )
    )
    val going = "go (agent-identifier :name \"wasm-dock@pekko\")"
    assertEquals(
      guest.receive(request(going)).map(_.destination.map(_.name)),
      Right(Some("wasm-dock@pekko"))
    )
  }

  test("移動の会話のメッセージは、モジュールからは送れない") {
    def said(protocol: String): Seq[String] =
      contents(
        started("").receive(
          request(
            s"say (request :receiver (set (agent-identifier :name wasm-dock@pekko)) :protocol $protocol :content \"move\")"
          )
        )
      )
    assertEquals(said("other"), Seq("move"))
    assertEquals(said("WASM-mobility-1"), Seq("forbidden 0"))
  }

  test("合わない状態は、拒否する") {
    val guest = load(limits).fold(fail(_), identity)
    assert(guest.resume(ByteVector(1, 2, 3)).isLeft)
  }

  test("トラップした呼び出しで頼まれたことは、行わない") {
    assert(started("").receive(request("trap")).isLeft)
  }

  test("終わらない呼び出しは、時間の上限で止まる") {
    val before = Thread.getAllStackTraces.size
    val stopped = started("").receive(request("spin"))
    assertEquals(stopped, Left("did not finish within 500 milliseconds"))
    // 割り込みで、本当に止まっています
    val running =
      Thread.getAllStackTraces.keySet.stream
        .filter(_.getName == "wasm-agent")
        .count
    assertEquals(running, 0L, s"of $before threads")
  }

  test("メモリは、上限までしか増えない") {
    assertEquals(contents(started("").receive(request("eat"))), Seq("pages 8"))
    // 起動に要る大きさが上限を超えるモジュールは、ロードしません
    assert(load(limits.copy(memoryPages = 1)).isLeft)
  }

  test("プロトコルで使ってよいと決めた機能を、すべて動かせる") {
    val code =
      Using.resource(getClass.getResourceAsStream("/features.wasm"))(stream => {
        ByteVector.view(stream.readAllBytes())
      })
    val features = EndiveRuntime.load(code).instantiate(Nil, limits)
    assertEquals(features.call("f", Seq(41)), 0)
  }

  test("モジュールでないバイト列は、ロードしない") {
    val broken = Guest.load(EndiveRuntime, ByteVector(1, 2, 3), reach, limits)
    assert(broken.isLeft)
    // 公開するものの無い、空のモジュールです
    val empty = ByteVector(0, 'a', 's', 'm', 1, 0, 0, 0)
    val refused = Guest.load(EndiveRuntime, empty, reach, limits)
    assert(refused.left.exists(_.contains("does not export")), refused)
  }

  test("タイマーを使うモジュールが、起こされる関数を公開していなければ、ロードしない") {
    // wake_after をインポートするだけのモジュールです
    val header = ByteVector(0, 'a', 's', 'm', 1, 0, 0, 0)
    val types = ByteVector(1, 5, 1, 0x60, 1, 0x7f, 0)
    val from = ByteVector.view("jade_agent_1".getBytes)
    val name = ByteVector.view("wake_after".getBytes)
    val imports =
      ByteVector(2, 27, 1, 12) ++ from ++ ByteVector(10) ++ name ++
        ByteVector(0, 0)
    val refused =
      Guest.load(EndiveRuntime, header ++ types ++ imports, reach, limits)
    val missing = refused.left.toOption.toSeq.flatMap(_.split("\\W+"))
    assert(missing.contains("wake"), refused)
  }
}
