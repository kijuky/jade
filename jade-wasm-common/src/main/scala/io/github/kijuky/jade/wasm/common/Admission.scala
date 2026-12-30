package io.github.kijuky.jade.wasm.common

import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.PlatformName

import java.util.Locale

/** 移動してくるエージェントを、どこの、どのモジュールなら受け入れ、何を使わせるかです。 */
final class Admission private (
    allowed: Map[(String, CodeHash), Seq[Permission]]
) {

  /** `platform` から来る、`code` のモジュールを受け入れます。使わせるのは、宣言のうち `permissions` にあるものだけです。 */
  def allow(
      platform: PlatformName,
      code: CodeHash,
      permissions: Permission*
  ): Admission =
    new Admission(
      allowed.updated(Admission.key(platform) -> code, permissions)
    )

  /** 使わせるものです。受け入れなければ `None` です。 */
  private[wasm] def permissions(
      sender: AgentId,
      code: CodeHash
  ): Option[Seq[Permission]] =
    sender.platformName.flatMap(platform => {
      allowed.get(Admission.key(platform) -> code)
    })
}

object Admission {

  /** すべて拒否します。ここに `allow` で足していきます。 */
  val none: Admission = new Admission(Map.empty)

  private def key(platform: PlatformName): String =
    platform.toLowerCase(Locale.ROOT)
}
