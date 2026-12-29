package io.github.kijuky.jade.pekko.df

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.pekko.df.federation.Federation
import io.github.kijuky.jade.pekko.df.federation.Iterations

import java.time.Duration

/** DF が覚えていることです。 */
private[df] final case class DfState(
    catalog: Catalog,
    federation: Federation,
    iterations: Iterations
)

/** 依頼を処理した結果です。`waiting` は、返事を待ち始めた会話と、その期限です。 */
private[df] final case class Outcome(
    state: DfState,
    replies: Seq[AclMessage],
    waiting: Option[(String, Duration)]
)
