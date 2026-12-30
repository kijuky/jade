package io.github.kijuky.jade.common.dialogue

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.MessageTemplate
import io.github.kijuky.jade.common.model.Performative

import java.time.Duration
import scala.collection.mutable
import scala.util.Success
import scala.util.Try

class TwoPhaseCommitSuite extends munit.FunSuite {
  private val alice = AgentId("alice@test")
  private val bob = AgentId("bob@test")
  private val carol = AgentId("carol@test")

  private class Voter(vote: Performative) extends Participant[Try] {
    val done: mutable.Buffer[String] = mutable.Buffer.empty

    private def answer(
        what: String,
        asked: AclMessage,
        performative: Performative
    ): Try[AclMessage] = {
      done.append(what)
      Success(asked.reply(performative))
    }

    override def propose(cfp: AclMessage): Try[AclMessage] =
      answer("propose", cfp, Performative.Propose)

    override def prepare(query: AclMessage): Try[AclMessage] =
      answer("prepare", query, vote)

    override def commit(accept: AclMessage): Try[AclMessage] =
      answer("commit", accept, Performative.Inform)

    override def abort(reject: AclMessage): Try[AclMessage] =
      answer("abort", reject, Performative.Inform)
  }

  private def commit(voters: (AgentId, Voter)*): Seq[String] = {
    val talks = Talks()
    val got = mutable.Buffer.empty[String]
    voters.foreach((agent, voter) => {
      talks.start(
        agent,
        TwoPhaseCommit
          .respond[Try](MessageTemplate.performative(Performative.Cfp))(voter)
      )(_ => ())
    })
    val cfp = AclMessage(Performative.Cfp, Seq(bob, carol), "job")
    talks.start(
      alice,
      TwoPhaseCommit.commit[Try](cfp, Duration.ofSeconds(5))
    )({
      case TwoPhaseCommit.Outcome.Committed(_) => got.append("committed")
      case TwoPhaseCommit.Outcome.Aborted(_)   => got.append("aborted")
    })
    talks.settle()
    got.toSeq
  }

  test("全員が準備できると、全員が実行する") {
    val (one, two) = (Voter(Performative.Confirm), Voter(Performative.Confirm))

    assertEquals(commit(bob -> one, carol -> two), Seq("committed"))
    assertEquals(one.done.toSeq, Seq("propose", "prepare", "commit"))
    assertEquals(two.done.toSeq, Seq("propose", "prepare", "commit"))
  }

  test("1 人でも準備できなければ、準備した相手は取り消す") {
    val ready = Voter(Performative.Confirm)
    val unready = Voter(Performative.Disconfirm)

    assertEquals(commit(bob -> ready, carol -> unready), Seq("aborted"))
    assertEquals(ready.done.toSeq, Seq("propose", "prepare", "abort"))
    assertEquals(unready.done.toSeq, Seq("propose", "prepare"))
  }

  test("提案の返信が無い相手が居れば、準備を頼まずに取り消す") {
    val ready = Voter(Performative.Confirm)

    assertEquals(commit(bob -> ready), Seq("aborted"))
    assertEquals(ready.done.toSeq, Seq("propose", "abort"))
  }
}
