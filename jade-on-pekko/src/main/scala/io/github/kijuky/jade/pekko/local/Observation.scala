package io.github.kijuky.jade.pekko.local

/** エージェントの観測の種類です。Sniffer は通信だけを、Introspector は状態の変化も見ます。 */
private[pekko] enum Observation {
  case Sniff, Debug
}
