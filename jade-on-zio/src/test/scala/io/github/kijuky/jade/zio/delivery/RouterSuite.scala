package io.github.kijuky.jade.zio.delivery

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.Performative
import io.github.kijuky.jade.common.model.PlatformName
import io.github.kijuky.jade.common.model.TransportAddress
import io.github.kijuky.jade.zio.ZioTesting
import zio.Queue
import zio.Scope
import zio.UIO
import zio.ZIO

class RouterSuite extends munit.FunSuite {
  private val sender = AgentId("sender@zio")
  private val down = TransportAddress("http://down/acc")
  private val up = TransportAddress("http://up/acc")

  // このプラットフォームに居るのは送り主だけです。`up` だけが 200 を返します
  private def route[A](to: AgentId)(
      check: (Queue[AclMessage], Queue[TransportAddress]) => UIO[A]
  ): A =
    ZioTesting.run(for {
      local <- Queue.unbounded[AclMessage]
      posted <- Queue.unbounded[TransportAddress]
      router <- router(local, posted)
      message = AclMessage(Performative.Inform, Seq(to), "x")
      _ <- router.route(message.copy(sender = Some(sender)))
      result <- check(local, posted)
    } yield result)

  private def router(
      local: Queue[AclMessage],
      posted: Queue[TransportAddress]
  ): ZIO[Scope, Nothing, Router] =
    ZIO
      .scope
      .flatMap(Outboxes.make)
      .map(outboxes => {
        Router(
          PlatformName("zio"),
          AgentId("ams@zio"),
          (name, message) => {
            ZIO.when(name.localName == sender.localName)(
              local.offer(message)
            ).map(
              _.isDefined
            )
          },
          None,
          (url, _, _) => posted.offer(url).as(if (url == up) 200 else 500),
          outboxes
        )
      })

  private def failure(message: AclMessage) =
    (message.performative, message.sender.map(_.name))

  test("どの URL にも届かなければ、送り主に AMS の FAILURE を返す") {
    val got =
      route(AgentId("far@other", Seq(down, down)))((local, posted) => {
        local.take.zip(posted.takeAll.map(_.toList))
      })
    assertEquals(
      (failure(got.head), got.last),
      ((Performative.Failure, Option("ams@zio")), Seq(down, down))
    )
  }

  test("届かない URL の次を試し、届けば知らせない") {
    val got =
      route(AgentId("far@other", Seq(down, up)))((local, posted) => {
        posted.take.zip(posted.take).zip(local.size)
      })
    assertEquals(got, (down, up, 0))
  }

  test("このプラットフォームに居ない宛先にも、送り主に AMS の FAILURE を返す") {
    val got =
      route(AgentId("nobody@zio", Seq(up)))((local, posted) => {
        local.take.zip(posted.size)
      })
    assertEquals(
      (failure(got.head), got.last),
      ((Performative.Failure, Option("ams@zio")), 0)
    )
  }
}
