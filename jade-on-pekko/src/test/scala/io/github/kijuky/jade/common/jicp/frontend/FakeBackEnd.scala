package io.github.kijuky.jade.common.jicp.frontend

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.Future

/** 処理した数と、閉じられたかを覚えるだけの BackEnd です。 */
final class FakeBackEnd extends BackEnd {
  val closed: AtomicBoolean = AtomicBoolean()
  val handled: AtomicInteger = AtomicInteger()

  override def properties: Seq[(String, String)] = Nil

  override def resynchronising(): Unit = ()

  override def resynchronised(): Unit = ()

  override def handle(command: FrontCommand): Future[FrontCommand] = {
    handled.incrementAndGet()
    Future.successful(command)
  }

  override def close(): Unit = closed.set(true)
}
