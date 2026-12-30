package io.github.kijuky.jade.common.content

import io.github.kijuky.jade.common.acl.Expression

/** FIPA-SL の文字列の書き方です。 */
private[content] object Words {
  // JADE の SLParser が、ほかの意味に読むものは、引用符で囲みます
  private val Illegal = "#0123456789:-+.?"
  private val Reserved = Set("true", "false")

  def write(value: String): Expression =
    if (isWord(value)) Expression.Verbatim(value) else Expression.Quoted(value)

  private def isWord(value: String): Boolean =
    value.nonEmpty && !Illegal.contains(value.head) &&
      !Reserved(value.toLowerCase) &&
      value.forall(c => c > ' ' && c < 0x7f && !"()\"".contains(c))
}
