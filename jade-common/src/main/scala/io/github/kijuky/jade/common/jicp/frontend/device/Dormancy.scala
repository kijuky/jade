package io.github.kijuky.jade.common.jicp.frontend.device

import io.github.kijuky.jade.common.FrontEndOptions

import java.time.Clock
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** 使っていない接続を、いつ閉じて休むかを決めます。 */
private[device] final class Dormancy(options: FrontEndOptions)(using
    clock: Clock
) {
  private val used = AtomicReference(clock.instant)
  private val asleep = AtomicBoolean()

  /** コマンドをやりとりしました。 */
  def touch(): Unit = used.set(clock.instant)

  /** 休む時間になりました。 */
  def due: Boolean = !asleep.get() && left.exists(!_.isPositive)

  /** 接続を確かめるより先に休むなら、それまでの時間です。 */
  def soon: Option[Duration] =
    left.filter(_.compareTo(options.keepAlive) < 0)

  /** 送るものを待つ時間です。過ぎたら、休むか、接続を確かめます。休んでいる間は、確かめません。 */
  def patience: Duration =
    if (asleep.get()) Dormancy.Forever else soon.getOrElse(options.keepAlive)

  private def left: Option[Duration] =
    options.dropDown.map(_.minus(Duration.between(used.get(), clock.instant)))

  def resting: Boolean = asleep.get()

  def rest(): Unit = asleep.set(true)

  /** 起きます。休んでいなければ `false` です。 */
  def wake(): Boolean = {
    touch()
    asleep.getAndSet(false)
  }
}

private object Dormancy {
  private val Forever = Duration.ofDays(1)
}
