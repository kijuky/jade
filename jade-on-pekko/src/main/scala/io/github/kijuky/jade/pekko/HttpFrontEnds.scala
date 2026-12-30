package io.github.kijuky.jade.pekko

import io.github.kijuky.jade.pekko.assembly.Scopes
import io.github.kijuky.jade.pekko.jicp.frontend.FrontEndServer
import org.apache.pekko.actor.ClassicActorSystemProvider

/** HTTP の POST でつなぐ FrontEnd を受け付けます。HTTP しか通さないネットワークの中からも参加できます。
  *
  * FrontEnd の `-connection-manager` に、JADE の `jade.imtp.leap.http.HTTPFEDispatcher` を指定します。
  *
  * 暗号化しないので、待ち受けられるのは、自分のマシンからだけ接続できるアドレスです。ほかのマシンから受け付けるには、`security.containers`
  * で証明書を指定して HTTPS にします。
  */
object HttpFrontEnds extends FrontEndServing {
  private[pekko] override val scopes: Scopes = Scopes.owned

  private[pekko] override val binding: FrontEndServer.Bind =
    FrontEndServer.http

  /** `system` の上で受け付けます。`system` は利用する側のもので、閉じても止めません。 */
  def on(system: ClassicActorSystemProvider): FrontEndEntries =
    FrontEndEntries(Scopes.on(system), binding)
}
