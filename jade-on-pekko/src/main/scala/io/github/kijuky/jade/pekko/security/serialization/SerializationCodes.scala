package io.github.kijuky.jade.pekko.security.serialization

/** Java の直列化の形の、区切りの番号です。 */
private[security] object SerializationCodes {
  val Magic = 0xaced0005
  val NullCode = 0x70
  val Reference = 0x71
  val ClassDescription = 0x72
  val ObjectCode = 0x73
  val StringCode = 0x74
  val ArrayCode = 0x75
  val EndBlock = 0x78
  val Serializable = 0x02
  val FirstHandle = 0x7e0000
}
