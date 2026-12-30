package io.github.kijuky.jade.wasm.common.mobility

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.Performative
import io.github.kijuky.jade.common.model.PlatformName
import io.github.kijuky.jade.wasm.common.Admission
import io.github.kijuky.jade.wasm.common.Counter
import io.github.kijuky.jade.wasm.common.Limits
import io.github.kijuky.jade.wasm.common.Permission
import io.github.kijuky.jade.wasm.common.WasmHost
import io.github.kijuky.jade.wasm.common.runtime.EndiveRuntime

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicLong
import scala.annotation.tailrec
import scala.collection.mutable
import scala.concurrent.duration.*

/** 手で進める時計です。 */
private final class ManualClock extends Clock {
  val now: AtomicLong = AtomicLong()

  override def instant: Instant = Instant.ofEpochMilli(now.get())

  override def getZone: ZoneId = ZoneOffset.UTC

  override def withZone(zone: ZoneId): Clock = this
}

/** 通信も時計も偽物の、いくつかのプラットフォームです。イベントを時刻の順に 1 つずつ進めます。
  *
  * @param network メッセージごとに、届くまでの時間を決めます。空なら届かず、2 つなら 2 度届きます
  * @param unreachable 送信者に、届かなかったと通知するかを決めます。届いていても通知することがあります
  * @param permissions プラットフォームごとの、移ってきたエージェントに使わせるものです
  */
private[wasm] final class World(
    platforms: Seq[String],
    network: AclMessage => Seq[FiniteDuration],
    unreachable: AclMessage => Boolean,
    permissions: String => Seq[Permission]
) {
  private given clock: ManualClock = ManualClock()

  private val limits = Limits.standard.copy(forwarding = 1.hour)

  val hosts: Map[String, WasmHost] =
    platforms
      .map(platform => {
        val admission =
          platforms.foldLeft(Admission.none)((rules, from) => {
            rules.allow(
              PlatformName(from),
              Counter.code.kind.hash,
              permissions(platform)*
            )
          })
        platform -> WasmHost(EndiveRuntime, admission, limits)
      })
      .toMap

  private val agents = mutable.Map.empty[String, Automaton]
  private val events = mutable.TreeMap.empty[(Long, Long), () => Unit]
  private val alarms = mutable.Map.empty[String, (Long, Long)]
  private val serial = AtomicLong()

  /** 外の相手 `me@test` に届いたメッセージの内容です。 */
  val answers: mutable.Buffer[String] = mutable.Buffer.empty

  /** 送られたすべてのメッセージです。 */
  val sent: mutable.Buffer[AclMessage] = mutable.Buffer.empty

  platforms.foreach(platform => {
    val dock = AgentId(s"dock@$platform")
    start(
      dock.name,
      hosts(platform).dock(dock, name => AgentId(s"$name@$platform"))
    )
  })

  def spawn(name: String, platform: String): Unit = {
    val id = AgentId(s"$name@$platform")
    val made = hosts(platform).agent(id, Counter.code, Nil)
    start(id.name, made.fold(sys.error, identity))
  }

  def request(to: String, content: String): Unit =
    post(
      AclMessage(Performative.Request, Seq(AgentId(to)), content)
        .copy(sender = Some(AgentId("me@test")))
    )

  /** モジュールを動かしているエージェントの名前です。 */
  def running: Seq[String] =
    agents.collect { case (name, Resident(phase = _: Phase.Running)) =>
      name
    }.toSeq

  /** エージェントとして残っているものの名前です。 */
  def names: Set[String] = agents.keySet.toSet

  /** `duration` だけ進めます。1 つ進めるごとに `check` を呼びます。 */
  @tailrec
  def advance(duration: FiniteDuration)(check: => Unit): Unit = {
    val until = clock.now.get() + duration.toMillis
    events.headOption.filter({ case ((at, _), _) => at <= until }) match {
      case Some((key @ (at, _), event)) =>
        clock.now.set(at)
        events.remove(key)
        event()
        check
        advance((until - at).millis)(check)
      case None => clock.now.set(until)
    }
  }

  private def after(delay: FiniteDuration)(event: => Unit): (Long, Long) = {
    val key = (clock.now.get() + delay.toMillis, serial.incrementAndGet())
    events.put(key, () => event)
    key
  }

  private def start(name: String, agent: Automaton): Unit = {
    agents.put(name, agent)
    perform(name, agent.begin)
  }

  private def perform(name: String, reaction: Reaction): Unit = {
    agents.put(name, reaction.next)
    reaction.effects.foreach {
      case Effect.Send(message) =>
        val written = message.copy(sender = Some(AgentId(name)))
        sent += written
        post(written)
      case Effect.WakeAfter(delay) =>
        alarms.remove(name).foreach(events.remove)
        alarms.put(name, after(delay)(tell(name)(_.wake)))
      case Effect.Spawn(local, agent, refused) =>
        val made = s"$local@${platformOf(name)}"
        if (agents.contains(made))
          post(refused().copy(sender = Some(AgentId(name))))
        else start(made, agent)
      case Effect.Stop =>
        agents.remove(name).foreach(_.close())
        alarms.remove(name).foreach(events.remove)
      case Effect.Log(_) => ()
    }
  }

  private def tell(name: String)(event: Automaton => Reaction): Unit = {
    agents.get(name).foreach(agent => perform(name, event(agent)))
  }

  private def platformOf(name: String): String =
    name.dropWhile(_ != '@').drop(1)

  // 同じプラットフォームの中では、失われも遅れもしません
  private def post(message: AclMessage): Unit =
    message.receivers.foreach(receiver => {
      val from = message.sender.fold("")(_.name)
      val inside = platformOf(from) == platformOf(receiver.name)
      val delays = if (inside) Seq(Duration.Zero) else network(message)
      delays.foreach(delay => {
        after(delay)(deliver(receiver.name, message))
      })
      if (!inside && unreachable(message)) bounce(message)
    })

  private def deliver(name: String, message: AclMessage): Unit =
    if (name == "me@test") answers += message.content
    else if (agents.contains(name)) tell(name)(_.receive(message))
    else bounce(message)

  private def bounce(message: AclMessage): Unit =
    if (message.performative != Performative.Failure)
      message.sender.foreach(sender => {
        val failure =
          message
            .reply(Performative.Failure, "((action ams) (internal-error x))")
            .copy(sender = Some(AgentId("ams@somewhere")))
        after(1.milli)(deliver(sender.name, failure))
      })
}

private[wasm] object World {
  def reliable(platforms: String*): World =
    World(
      platforms,
      _ => Seq(1.milli),
      _ => false,
      _ => Counter.permissions
    )
}
