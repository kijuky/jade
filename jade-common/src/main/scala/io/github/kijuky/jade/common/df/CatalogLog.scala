package io.github.kijuky.jade.common.df

import io.github.kijuky.jade.common.acl.AclCodec
import io.github.kijuky.jade.common.acl.Expression

import java.time.Clock

/** DF の登録と購読を、変化の並びにします。 */
private[df] object CatalogLog {

  /** `old` から `next` への変化です。 */
  def changes(old: Catalog, next: Catalog): Seq[Seq[String]] = {
    val gone = (old.entries.keySet -- next.entries.keySet).map(Seq("gone", _))
    val entries =
      changed(old.entries, next.entries).map((key, description) => {
        Seq("entry", key, DescriptionCodec.write(description).render)
      })
    val left =
      (old.subscriptions.keySet -- next.subscriptions.keySet)
        .map((sender, conversation) => Seq("left", sender, conversation))
    val subscriptions =
      changed(old.subscriptions, next.subscriptions)
        .map((_, found) => Seq("subscribed", AclCodec.encode(found.message)))
    (gone ++ entries ++ left ++ subscriptions).toSeq
  }

  /** 変化を順にたどります。期限の切れた登録は残しません。 */
  def replay(changes: Seq[Seq[String]])(using clock: Clock): Catalog = {
    val all = changes.foldLeft(Catalog())(step)
    val now = clock.instant()
    all.copy(entries =
      all.entries.filterNot((_, found) => found.isExpired(now))
    )
  }

  private def step(catalog: Catalog, change: Seq[String])(using
      Clock
  ): Catalog =
    change match {
      case Seq("entry", key, description) =>
        Expression
          .parse(description)
          .fold(
            _ => catalog,
            found => {
              val entry = DescriptionCodec.read(found)
              catalog.copy(entries = catalog.entries.updated(key, entry))
            }
          )
      case Seq("gone", key) =>
        catalog.copy(entries = catalog.entries.removed(key))
      case Seq("subscribed", message)        => subscribed(catalog, message)
      case Seq("left", sender, conversation) =>
        val left = catalog.subscriptions.removed((sender, conversation))
        catalog.copy(subscriptions = left)
      case _ => catalog
    }

  private def subscribed(catalog: Catalog, source: String): Catalog = {
    val restored =
      for {
        message <- AclCodec.decode(source)
        (iota, wanted) <- DfCodec.readSubscription(message.content)
        // 最初の通知は、前に送ってあります
        (next, _) = catalog.subscribe(message, iota, wanted)
      } yield next
    restored.getOrElse(catalog)
  }

  private def changed[K, V <: AnyRef](
      old: Map[K, V],
      next: Map[K, V]
  ): Map[K, V] =
    next.filterNot((key, value) => old.get(key).exists(_ eq value))
}
