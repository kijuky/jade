package io.github.kijuky.jade.common.df

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.Clock
import java.util.concurrent.atomic.AtomicInteger
import scala.jdk.CollectionConverters.*

/** DF の登録と購読を残すファイルです。変化を末尾に足し、増えすぎたら、今のものだけに書き直します。 */
private[df] final class CatalogFile(file: Path) {

  // 書くのに失敗した後は、行の途中で切れているかもしれないので、次に全体を書き直します
  private val written = AtomicInteger(Int.MaxValue)

  /** 前に残したものです。
    *
    * @throws IOException 読めないか、DF のものではないファイルのときです
    */
  def read()(using Clock): Catalog =
    if (!Files.exists(file)) Catalog()
    else {
      Files.readAllLines(file).asScala.toSeq match {
        case CatalogLog.Header +: lines => CatalogLog.replay(lines)
        case Nil                        => Catalog()
        case _ => throw IOException(s"$file is not written by a DF")
      }
    }

  /** `old` から `next` への変化を残します。 */
  def record(old: Catalog, next: Catalog)(using Clock): Unit = {
    val lines = CatalogLog.changes(old, next)
    if (lines.nonEmpty) {
      val size = written.getAndSet(Int.MaxValue)
      val live = next.entries.size + next.subscriptions.size
      if (size > live * 2 + CatalogFile.Slack) {
        rewrite(next)
      } else {
        Files.write(file, lines.asJava, StandardOpenOption.APPEND)
        written.set(size + lines.size)
      }
    }
  }

  /** 今のものだけに書き直します。書いている途中で止まっても、前の内容が残ります。 */
  def rewrite(catalog: Catalog)(using Clock): Unit = {
    val lines = CatalogLog.changes(Catalog(), catalog)
    val fresh = file.resolveSibling(s"${file.getFileName}.new")
    Files.write(fresh, (CatalogLog.Header +: lines).asJava)
    Files.move(fresh, file, StandardCopyOption.REPLACE_EXISTING)
    written.set(lines.size)
  }
}

private object CatalogFile {

  // これより短い記録は、書き直しません
  private val Slack = 1000
}
