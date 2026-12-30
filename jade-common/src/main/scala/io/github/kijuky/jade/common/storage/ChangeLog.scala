package io.github.kijuky.jade.common.storage

import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.atomic.AtomicInteger
import scala.jdk.CollectionConverters.*
import scala.util.Try

/** 変化を末尾に足していくファイルです。増えすぎたら、今のものだけに書き直します。持ち主だけが読めます。
  *
  * 1 行が 1 つの変化です。値は、区切りや改行を含まないように URL エンコードします。
  *
  * @param header 1 行目です。ほかのファイルを、誤って上書きしないためのものです
  */
private[jade] final class ChangeLog(file: Path, header: String) {

  // 書くのに失敗した後は、行の途中で切れているかもしれないので、次に全体を書き直します
  private val written = AtomicInteger(Int.MaxValue)

  /** 前に残した変化です。途中で切れた行は、読み飛ばします。
    *
    * @throws IOException 読めないか、`header` の違うファイルのときです
    */
  def read(): Seq[Seq[String]] =
    if (!Files.exists(file)) Nil
    else {
      Files.readAllLines(file).asScala.toSeq match {
        case `header` +: lines =>
          lines.flatMap(line => {
            Try(
              line
                .split("\t", -1)
                .toSeq
                .map(URLDecoder.decode(_, StandardCharsets.UTF_8))
            ).toOption
          })
        case Nil => Nil
        case _   => throw IOException(s"$file is not a $header file")
      }
    }

  /** 変化を残します。
    *
    * @param all 今のものだけを作り直す変化です
    * @param live 今のものの数です
    */
  def append(changes: Seq[Seq[String]], live: Int)(
      all: => Seq[Seq[String]]
  ): Unit = {
    if (changes.nonEmpty) {
      val size = written.getAndSet(Int.MaxValue)
      if (size > live * 2 + ChangeLog.Slack) {
        rewrite(all)
      } else {
        Files.write(
          file,
          changes.map(line).asJava,
          StandardOpenOption.APPEND
        )
        written.set(size + changes.size)
      }
    }
  }

  /** `all` だけに書き直します。書いている途中で止まっても、前の内容が残ります。 */
  def rewrite(all: Seq[Seq[String]]): Unit = {
    val fresh = file.resolveSibling(s"${file.getFileName}.new")
    Files.deleteIfExists(fresh)
    Files.createFile(fresh, attributes(fresh)*)
    Files.write(fresh, (header +: all.map(line)).asJava)
    Files.move(fresh, file, StandardCopyOption.REPLACE_EXISTING)
    written.set(all.size)
  }

  private def attributes(created: Path) =
    if (created.getFileSystem.supportedFileAttributeViews.contains("posix"))
      Seq(
        PosixFilePermissions.asFileAttribute(
          PosixFilePermissions.fromString("rw-------")
        )
      )
    else Nil

  private def line(values: Seq[String]): String =
    values
      .map(URLEncoder.encode(_, StandardCharsets.UTF_8))
      .mkString("\t")
}

private[jade] object ChangeLog {

  // これより短い記録は、書き直しません
  private val Slack = 1000
}
