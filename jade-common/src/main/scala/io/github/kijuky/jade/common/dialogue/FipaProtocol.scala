package io.github.kijuky.jade.common.dialogue

/** `AclMessage.protocol` に書く、プロトコルの名前です。JADE の `FIPANames.InteractionProtocol` と同じです。 */
object FipaProtocol {
  val Request: String = "fipa-request"
  val Query: String = "fipa-query"
  val RequestWhen: String = "fipa-request-when"
  val ContractNet: String = "fipa-contract-net"
  val IteratedContractNet: String = "fipa-iterated-contract-net"
  val Propose: String = "fipa-propose"
  val Subscribe: String = "fipa-subscribe"

  /** JADE の `TwoPhConstants.JADE_TWO_PHASE_COMMIT` です。 */
  val TwoPhaseCommit: String = "Jade-Two-Phase-Commit"
}
