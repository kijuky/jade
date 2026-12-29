package io.github.kijuky.jade.pekko.security

import scala.util.Try

/** 暗号の処理の例外を、理由の文字列にします。 */
private[security] object Attempts {

  def attempt[A](work: => A): Either[String, A] =
    Try(work).toEither.left.map(_.toString)
}
