package io.github.kijuky.jade.pekko

import io.github.kijuky.jade.pekko.assembly.Scopes
import io.github.kijuky.jade.pekko.jicp.frontend.FrontEndServer

/** 渡された `ActorSystem` の上で FrontEnd を受け付けるエントリーポイントです。[[FrontEnds.on]] か [[HttpFrontEnds.on]] で作ります。 */
final class FrontEndEntries private[pekko] (
    private[pekko] override val scopes: Scopes,
    private[pekko] override val binding: FrontEndServer.Bind
) extends FrontEndServing
