package io.github.kijuky.jade

import jade.imtp.leap.FrontEndStub
import jade.imtp.leap.JICP.BIBEDispatcher

/** JICPServer が使う BackEnd です。 */
class BibeReconnectSuite extends InpReconnectSuite {

  override protected def newBackEnd(): BackEnd = {
    val dispatcher = BIBEDispatcher()
    val stub = FrontEndStub(dispatcher)
    val field = classOf[BIBEDispatcher].getDeclaredField("myStub")
    field.setAccessible(true)
    field.set(dispatcher, stub)
    BackEnd(dispatcher, stub)
  }
}
