package io.github.kijuky.jade.common.local

import io.github.kijuky.jade.common.Endpoint
import io.github.kijuky.jade.common.Host
import io.github.kijuky.jade.common.Port
import io.github.kijuky.jade.common.model.TransportAddress

class MtpRequestSuite extends munit.FunSuite {

  private def read(address: String): (String, Int) = {
    val found = MtpRequest.endpoint(TransportAddress(address))
    (found.host.value, found.port.number)
  }

  test("待ち受けるアドレスを読む") {
    assertEquals(
      MtpRequest.endpoint(TransportAddress("")),
      Endpoint(Host.Loopback, Port.Any)
    )
    assertEquals(read("http://127.0.0.1:7000/acc"), ("127.0.0.1", 7000))
    assertEquals(read("https://[::1]:7000"), ("[::1]", 7000))
    assertEquals(read("http://localhost/acc"), ("localhost", 7778))
    assertEquals(read("corbaloc::localhost:3000/key"), ("localhost", 3000))
    assertEquals(
      read("corbaloc:iiop:1.2@localhost:3000/key"),
      ("localhost", 3000)
    )
  }

  test("読めないアドレスは断る") {
    Seq("IOR:00", "http://", "http://a:70000", "ftp://a:1", "a:1").foreach(
      address => intercept[IllegalArgumentException](read(address))
    )
  }
}
