package io.github.kijuky.jade.pekko.security

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.Security
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.PlatformName
import io.github.kijuky.jade.common.model.TransportAddress
import io.github.kijuky.jade.pekko.PekkoPlatform
import io.github.kijuky.jade.pekko.TestClock.given
import io.github.kijuky.jade.pekko.cluster.ContainerTools
import io.github.kijuky.jade.pekko.interop.JadeEchoAgent
import io.github.kijuky.jade.pekko.interop.JadeOutput
import io.github.kijuky.jade.pekko.interop.JadeProcesses
import io.github.kijuky.jade.pekko.security.TestCertificates

import scala.util.Using

/** オリジナルの JADE の HTTPS の MTP と、HTTPS でメッセージを往復させます。 */
class TlsSuite extends JadeOutput {

  test("HTTPS で、JADE のエージェントに尋ねて答えを受け取る") {
    val file = TestCertificates.keyStore
    val tls = TestCertificates.context(file)
    Using.resource(
      ContainerTools.await(
        PekkoPlatform.start(
          PlatformName("secure"),
          Endpoint.loopback(Port.Any),
          100,
          Security(Some(tls), None, true)
        )
      )
    )(pekko => {
      assert(pekko.address.startsWith("https://"), pekko.address)
      val jadePort = ContainerTools.freePort.toString
      val jadeAddress = s"https://127.0.0.1:${ContainerTools.freePort}/acc"
      val jade =
        JadeProcesses.boot(
          Seq(
            "-host",
            "127.0.0.1",
            "-port",
            jadePort,
            "-local-host",
            "127.0.0.1",
            "-local-port",
            jadePort,
            "-platform-id",
            "tls",
            "-mtp",
            s"jade.mtp.http.MessageTransportProtocol($jadeAddress)",
            "-jade_mtp_http_https_keyStoreType",
            "JKS",
            "-jade_mtp_http_https_keyStoreFile",
            file.toString,
            // 接続してくる相手にも、証明書を求めます
            "-jade_mtp_http_https_needClientAuth",
            "yes",
            "-jade_mtp_http_https_trustManagerClass",
            "jade.mtp.http.https.FriendListAuthentication",
            "-jade_mtp_http_https_friendListFile",
            file.toString,
            "-jade_mtp_http_https_friendListFilePass",
            TestCertificates.password,
            "-jade_mtp_http_https_keyStorePass",
            TestCertificates.password,
            "-agents",
            s"answerer:${classOf[JadeEchoAgent].getName}"
          )
        )
      Using.resource(JadeProcesses.jadeResource(jade))(_ => {
        val to = AgentId("answerer@tls", Seq(TransportAddress(jadeAddress)))
        assertEquals(TlsTools.ask(pekko, to, 30), "jade:hello")
      })
    })
  }
}
