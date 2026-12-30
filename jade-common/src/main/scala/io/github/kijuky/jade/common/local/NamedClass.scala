package io.github.kijuky.jade.common.local

import io.github.kijuky.jade.common.model.ClassName

import scala.util.Try

/** 名前で指定されたクラスを、引数の無いコンストラクターで作ります。 */
private[jade] object NamedClass {

  /** `kind` を継承していなければ `None` です。 */
  // 型を確かめるまでは、クラスを初期化しません。名前は、ネットワークの向こうから届きます
  def create[A](
      className: ClassName,
      loader: ClassLoader,
      kind: Class[A]
  ): Option[A] =
    Try(Class.forName(className, false, loader))
      .filter(kind.isAssignableFrom)
      .flatMap(found => {
        Try(found.asSubclass(kind).getDeclaredConstructor().newInstance())
      })
      .toOption
}
