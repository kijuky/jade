package io.github.kijuky.jade.common.df

import io.github.kijuky.jade.common.acl.AclCodec
import io.github.kijuky.jade.common.acl.Expression

import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Clock
import scala.util.Try

/** DF の登録と購読の変化を、1 行ずつの記録にします。値は、区切りや改行を含まないように URL エンコードします。 */
private[df] object CatalogLog {

  /** 記録の 1 行目です。ほかのファイルを、誤って上書きしないためのものです。 */
  val Header: String = "jade-df-1"

  /** `old` から `next` への変化です。 */
  def changes(old: Catalog, next: Catalog): Seq[String] = {
    val gone =
      (old.entries.keySet -- next.entries.keySet).map(line("gone", _))
    val entries =
      changed(old.entries, next.entries).map((key, description) => {
        line("entry", key, DescriptionCodec.write(description).render)
      })
    val left =
      (old.subscriptions.keySet -- next.subscriptions.keySet)
        .map((sender, conversation) => line("left", sender, conversation))
    val subscriptions =
      changed(old.subscriptions, next.subscriptions)
        .map((_, found) => line("subscribed", AclCodec.encode(found.message)))
    (gone ++ entries ++ left ++ subscriptions).toSeq
  }

  /** 記録を順にたどります。期限の切れた登録は残しません。途中で切れた行は、読み飛ばします。 */
  def replay(lines: Seq[String])(using clock: Clock): Catalog = {
    val all = lines.foldLeft(Catalog())(step)
    val now = clock.instant()
    all.copy(entries =
      all.entries.filterNot((_, found) => found.isExpired(now))
    )
  }

  private def step(catalog: Catalog, line: String)(using Clock): Catalog =
    read(line) match {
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

  private def line(values: String*): String =
    values.map(URLEncoder.encode(_, StandardCharsets.UTF_8)).mkString("\t")

  private def read(line: String): Seq[String] =
    Try(
      line.split('\t').toSeq.map(URLDecoder.decode(_, StandardCharsets.UTF_8))
    )
      .getOrElse(Nil)
}
