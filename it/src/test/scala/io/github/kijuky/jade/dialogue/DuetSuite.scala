package io.github.kijuky.jade.dialogue

import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.pekko.cluster.ContainerTools
import io.github.kijuky.jade.pekko.cluster.JadeTools
import io.github.kijuky.jade.pekko.interop.JadeOutput
import jade.core.AID
import jade.core.Agent
import jade.lang.acl.ACLMessage

import java.util.concurrent.BlockingQueue
import java.util.concurrent.TimeUnit
import scala.concurrent.Promise
import scala.concurrent.duration.*

/** [[Duet]] と [[JadeDuetAgent]] を、同じプラットフォームで話させます。 */
private[dialogue] trait DuetSuite extends JadeOutput {
  override val munitTimeout: FiniteDuration = 90.seconds

  /** @param cancelled こちらの購読が取り消されると、購読の内容が入ります
    * @param partner JADE のポートと、[[JadeDuetAgent]] の名前を受け取り、`duet` という名前のエージェントを起動します。
    *   最後の引数を呼ぶと、JADE から始めた対話を確かめます
    */
  protected def talks(cancelled: BlockingQueue[String])(
      partner: (Port, String, () => Unit) => Unit
  ): Unit = {
    val port = ContainerTools.freePort
    val main = JadeTools.echoMain(port)
    val report = Promise[String]()
    val left = Promise[String]()
    main.acceptNewAgent("jade-duet", JadeDuetAgent(report, left)).start()
    val meets =
      () => {
        // こちらから始めた購読を、JADE が取り消しとして受け取っています
        assertEquals(ContainerTools.await(left.future), "news")
        main.acceptNewAgent("starter", Starter).start()
        assertEquals(ContainerTools.await(report.future), Duet.Responded)
        assertEquals(cancelled.poll(10, TimeUnit.SECONDS), "news")
      }
    try {
      partner(port, "jade-duet", meets)
    } finally {
      main.getPlatformController.kill()
    }
  }

  private object Starter extends Agent {
    override protected def setup(): Unit = {
      val go = ACLMessage(ACLMessage.INFORM)
      go.addReceiver(AID("jade-duet", AID.ISLOCALNAME))
      go.setProtocol("go")
      go.setContent("duet")
      send(go)
    }
  }
}
