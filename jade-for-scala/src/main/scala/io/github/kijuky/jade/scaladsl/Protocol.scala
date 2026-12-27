package io.github.kijuky.jade.scaladsl

import jade.domain.FIPANames.InteractionProtocol

/** FIPA の対話プロトコルです。 */
enum Protocol(val fipaName: String) {
  case Brokering extends Protocol(InteractionProtocol.FIPA_BROKERING)
  case ContractNet extends Protocol(InteractionProtocol.FIPA_CONTRACT_NET)
  case DutchAuction extends Protocol(InteractionProtocol.FIPA_DUTCH_AUCTION)
  case EnglishAuction extends Protocol(InteractionProtocol.FIPA_ENGLISH_AUCTION)
  case IteratedContractNet
      extends Protocol(InteractionProtocol.FIPA_ITERATED_CONTRACT_NET)
  case IteratedRequest
      extends Protocol(InteractionProtocol.ITERATED_FIPA_REQUEST)
  case Propose extends Protocol(InteractionProtocol.FIPA_PROPOSE)
  case Query extends Protocol(InteractionProtocol.FIPA_QUERY)
  case Recruiting extends Protocol(InteractionProtocol.FIPA_RECRUITING)
  case Request extends Protocol(InteractionProtocol.FIPA_REQUEST)
  case RequestWhen extends Protocol(InteractionProtocol.FIPA_REQUEST_WHEN)
  case Subscribe extends Protocol(InteractionProtocol.FIPA_SUBSCRIBE)
}

object Protocol {
  def of(fipaName: String): Option[Protocol] =
    values.find(_.fipaName == fipaName)
}
