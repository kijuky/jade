package io.github.kijuky.jade.pekko.interop.agents

import io.github.kijuky.jade.scaladsl.*
import io.github.kijuky.jade.scaladsl.Performative as JadePerformative
import jade.core.AID

import scala.concurrent.duration.*

/** 4 秒に 1 度だけ通知し、頼まれると答えます。その間、FrontEnd の接続は使われません。 */
private val jadeSeldom: ScalaAgent =
  ScalaAgent {
    every(4.seconds) {
      val judge = AID("judge", AID.ISLOCALNAME)
      send(Message(JadePerformative.Inform, Seq(judge), "tick"))
    }
    answer { case message @ JadePerformative.Request(content) =>
      message.reply(JadePerformative.Inform, s"seldom:$content")
    }
  }

class JadeSeldomAgent extends JadeAgent(jadeSeldom)
