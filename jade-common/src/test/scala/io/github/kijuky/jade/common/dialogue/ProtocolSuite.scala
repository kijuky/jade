package io.github.kijuky.jade.common.dialogue

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.MessageTemplate
import io.github.kijuky.jade.common.model.Performative

import scala.collection.mutable
import scala.util.Failure
import scala.util.Success
import scala.util.Try

class ProtocolSuite extends munit.FunSuite {
  private val alice = AgentId("alice@test")
  private val bob = AgentId("bob@test")
  private val carol = AgentId("carol@test")

  private def message(performative: Performative, content: String) =
    AclMessage(performative, Seq(bob, carol), content)
      .copy(replyBy = Some(Talks.Start.plusSeconds(10)))

  private def on(performative: Performative): MessageTemplate =
    MessageTemplate.performative(performative)

  /** `alice` の `dialogue` を、`others` の対話を相手に動かして、結果を返します。 */
  private def run[A](dialogue: Dialogue[Try, A])(
      others: (AgentId, Dialogue[Try, Any])*
  ): (Seq[A], Talks) = {
    val talks = Talks()
    val got = mutable.Buffer.empty[A]
    others.foreach((agent, other) => talks.start(agent, other)(_ => ()))
    talks.start(alice, dialogue)(got.append)
    talks.settle()
    (got.toSeq, talks)
  }

  private def summary(replies: Replies): (Seq[String], Seq[String]) = (
    replies.replies.map(reply => {
      s"${reply.sender.fold("")(_.localName)} ${reply.performative} ${reply.content}"
    }),
    replies.silent.map(_.localName)
  )

  test("AchieveRE: 引き受けた相手の結果と、断った相手の返信を集める") {
    val accepting =
      AchieveRE.respond[Try](on(Performative.Request))(request => {
        Success(Some(request.reply(Performative.Agree)))
      })(request => {
        Success(request.reply(Performative.Inform, s"did ${request.content}"))
      })
    val refusing =
      AchieveRE.respond[Try](on(Performative.Request))(request => {
        Success(Some(request.reply(Performative.Refuse, "busy")))
      })(_ => fail("断ったのに、処理した"))
    val seen = mutable.Buffer.empty[Performative]
    val (got, _) =
      run(
        AchieveRE.request[Try](
          message(Performative.Request, "it"),
          reply => Try(seen.append(reply.performative)).map(_ => ())
        )
      )(bob -> accepting, carol -> refusing)

    assertEquals(
      got.map(summary),
      Seq(
        (Seq("bob Agree ", "bob Inform did it", "carol Refuse busy"), Nil)
      )
    )
    assertEquals(
      seen.toSeq,
      Seq(Performative.Agree, Performative.Inform, Performative.Refuse)
    )
  }

  test("AchieveRE: 期限までに返信の無い相手は諦め、引き受けた相手は期限を過ぎても待つ") {
    val slow: Dialogue[Try, Unit] =
      for {
        request <- Dialogue.receive[Try](on(Performative.Request))
        _ <- Dialogue.send[Try](request.reply(Performative.Agree))
        // 期限の 20 秒後まで待ってから、結果を送ります
        _ <-
          Dialogue.receive[Try](
            on(Performative.Cancel),
            Some(Talks.Start.plusSeconds(30))
          )
        _ <- Dialogue.send[Try](request.reply(Performative.Inform, "late"))
      } yield ()
    val (got, talks) =
      run(AchieveRE.request[Try](message(Performative.Request, "it")))(
        bob -> slow
      )

    assertEquals(
      got.map(summary),
      Seq((Seq("bob Agree ", "bob Inform late"), Seq("carol")))
    )
    assertEquals(talks.now, Talks.Start.plusSeconds(30))
  }

  test("AchieveRE: 処理が失敗すると、理由を伝えずに FAILURE を返す") {
    val broken =
      AchieveRE.answer[Try](on(Performative.Request))(_ => {
        Failure(IllegalStateException("secret"))
      })
    val (got, talks) =
      run(AchieveRE.request[Try](message(Performative.Request, "it")))(
        bob -> broken,
        carol -> broken
      )

    assertEquals(
      got.map(summary),
      Seq((Seq("bob Failure ", "carol Failure "), Nil))
    )
    assertEquals(
      talks.failures.map(_.getMessage).toSeq,
      Seq("secret", "secret")
    )
  }

  private def contractor(price: Int, heard: mutable.Buffer[String]) =
    new Contractor[Try] {
      override def propose(cfp: AclMessage): Try[AclMessage] =
        Success(
          if (price > 0) cfp.reply(Performative.Propose, price.toString)
          else cfp.reply(Performative.Refuse, "no")
        )

      override def perform(
          proposal: AclMessage,
          accept: AclMessage
      ): Try[AclMessage] =
        Success(accept.reply(Performative.Inform, s"done ${proposal.content}"))

      override def lost(
          proposal: AclMessage,
          answer: Option[AclMessage]
      ): Try[Unit] =
        Success(
          heard.append(
            s"${proposal.content} ${answer.map(_.performative)}"
          )
        ).map(_ => ())
    }

  /** `prices` の値で応じる bob と carol です。0 なら断ります。 */
  private def contractors(heard: mutable.Buffer[String], prices: Int*) =
    Seq(bob, carol)
      .zip(prices)
      .map((agent, price) => {
        agent ->
          ContractNet.respond(on(Performative.Cfp))(contractor(price, heard))
      })

  private def cheapest(offers: Replies): Try[Seq[AclMessage]] =
    Success(
      offers
        .of(Performative.Propose)
        .minByOption(_.content.toInt)
        .map(_.reply(Performative.AcceptProposal))
        .toSeq
    )

  test("ContractNet: 選んだ相手の結果を受け取り、選ばなかった相手には断る") {
    val heard = mutable.Buffer.empty[String]
    val (got, _) =
      run(
        ContractNet.call[Try](message(Performative.Cfp, "job"))(cheapest)
      )(contractors(heard, 20, 10)*)

    assertEquals(got.map(summary), Seq((Seq("carol Inform done 10"), Nil)))
    assertEquals(heard.toSeq, Seq("20 Some(RejectProposal)"))
  }

  test("ContractNet: 提案が無ければ、何も頼まずに終わる") {
    val (got, _) =
      run(
        ContractNet.call[Try](message(Performative.Cfp, "job"))(cheapest)
      )(contractors(mutable.Buffer.empty, 0)*)

    assertEquals(got.map(summary), Seq((Nil, Nil)))
  }

  test("ContractNet: 同じ会話で、もう一度提案を募れる") {
    val rounds = mutable.Buffer.empty[Seq[String]]
    val heard = mutable.Buffer.empty[String]
    val (got, _) =
      run(ContractNet.call[Try](message(Performative.Cfp, "job"))(offers => {
        rounds.append(offers.replies.map(_.content))
        val next =
          if (rounds.size < 3) Performative.Cfp
          else Performative.AcceptProposal
        Success(offers.of(Performative.Propose).take(1).map(_.reply(next)))
      }))(contractors(heard, 20, 10)*)

    assertEquals(rounds.toSeq, Seq(Seq("20", "10"), Seq("20"), Seq("20")))
    assertEquals(got.map(summary), Seq((Seq("bob Inform done 20"), Nil)))
    assertEquals(heard.toSeq, Seq("10 Some(RejectProposal)"))
  }

  test("Propose: 受け入れるかどうかの返信を集める") {
    def deciding(performative: Performative) =
      Propose.respond[Try](on(Performative.Propose))(proposal => {
        Success(proposal.reply(performative))
      })
    val (got, _) =
      run(Propose.offer[Try](message(Performative.Propose, "tea")))(
        bob -> deciding(Performative.AcceptProposal),
        carol -> deciding(Performative.RejectProposal)
      )

    assertEquals(
      got.map(summary),
      Seq((Seq("bob AcceptProposal ", "carol RejectProposal "), Nil))
    )
  }
}
