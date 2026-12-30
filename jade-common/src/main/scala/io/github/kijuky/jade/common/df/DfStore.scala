package io.github.kijuky.jade.common.df

import io.github.kijuky.jade.common.df.federation.Federation
import io.github.kijuky.jade.common.df.federation.Iterations
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.Performative
import io.github.kijuky.jade.common.storage.ChangeLog

import java.nio.file.Path
import java.time.Clock
import java.util.concurrent.atomic.AtomicReference
import scala.util.Try

/** DF の登録と購読を持ち、[[persist]] の後は、変わるたびにファイルに残します。 */
private[jade] final class DfStore(warn: String => Unit)(using clock: Clock) {
  private val catalog = AtomicReference(Catalog())
  private val saving = AtomicReference(Option.empty[ChangeLog])

  /** DF が動き始めるときの状態です。 */
  def initial: DfState =
    DfState(catalog.get(), Federation.Empty, Iterations.Empty)

  /** 前に `file` に残したものを戻し、この後の変化を残します。今ある登録は、残っていたものより優先します。 */
  def persist(file: Path): Unit =
    synchronized({
      val kept = ChangeLog(file, "jade-df-1")
      val restored = CatalogLog.replay(kept.read())
      val present = catalog.get()
      val merged =
        Catalog(
          restored.entries ++ present.entries,
          restored.subscriptions ++ present.subscriptions
        )
      kept.rewrite(whole(merged))
      catalog.set(merged)
      saving.set(Some(kept))
    })

  /** 依頼に答えます。残せなければ、登録も購読も変えずに、失敗を返します。 */
  def answer(
      state: DfState,
      self: AgentId,
      message: AclMessage,
      limit: Int
  ): Outcome =
    synchronized({
      val before = state.copy(catalog = catalog.get())
      val outcome = DfAnswers.answer(before, self, message, limit)
      val next = outcome.state.catalog
      Try(saving.get().foreach(record(_, before.catalog, next))).fold(
        error => {
          warn(s"df cannot save: $error")
          val replies = outcome.replies.headOption.map(_ => failure(message))
          Outcome(before, replies.toSeq, None)
        },
        _ => {
          catalog.set(next)
          outcome
        }
      )
    })

  private def record(log: ChangeLog, old: Catalog, next: Catalog): Unit =
    log.append(
      CatalogLog.changes(old, next),
      next.entries.size + next.subscriptions.size
    )(whole(next))

  private def whole(catalog: Catalog): Seq[Seq[String]] =
    CatalogLog.changes(Catalog(), catalog)

  private def failure(message: AclMessage): AclMessage =
    DfCodec
      .readRequest(message.content)
      .fold(
        _ => message.reply(Performative.Failure, "((internal-error))"),
        DfReplies.failure(message, _, "internal-error")
      )
}
