package io.github.kijuky.jade.scaladsl

import jade.core.AID
import jade.domain.FIPAAgentManagement.Envelope
import jade.mtp.http.HTTPIO
import jade.mtp.http.XMLCodec

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.Date
import javax.xml.parsers.SAXParserFactory

/** HTTP の MTP が書く封筒と、読む封筒です。 */
class HttpEnvelopeSuite extends munit.FunSuite {
  // 𠮷 は、UTF-16 では 2 つの文字で表します
  private val names = Seq("受付@jade", "𠮷野家@jade", "café@jade", "echo@jade")
  private val boundary = "a-boundary".getBytes(StandardCharsets.US_ASCII)

  /** JDK の既定のパーサーで封筒を読みます。 */
  private def parse(xml: String): Envelope = {
    // HTTPServer は、指定が無ければ既定のパーサーのクラス名を XMLCodec に渡します
    val reader = SAXParserFactory.newInstance().newSAXParser().getXMLReader
    XMLCodec(reader.getClass.getName).parse(StringReader(xml))
  }

  /** `from` から送る要求の、本文です。 */
  private def body(from: String): Array[Byte] = {
    val envelope = Envelope()
    envelope.setFrom(AID(from, AID.ISGUID))
    envelope.setDate(Date(0))
    HTTPIO.createHTTPBody(envelope, boundary, Array[Byte]('x'))
  }

  /** 要求を受け取って、封筒の送り主の名前を読みます。 */
  private def received(body: Array[Byte]): String = {
    val header =
      "POST /acc HTTP/1.1\r\n" +
        "Content-Type: multipart/mixed; boundary=\"a-boundary\"\r\n\r\n"
    val xml = StringBuffer()
    HTTPIO.readAll(
      ByteArrayInputStream(header.getBytes(StandardCharsets.US_ASCII) ++ body),
      xml,
      ByteArrayOutputStream(),
      StringBuffer()
    )
    parse(xml.toString).getFrom.getName
  }

  /** 名前を文字参照にせず、`charset` でそのまま書いた本文です。 */
  private def raw(from: String, charset: Charset): Array[Byte] =
    String(body("NAME"), StandardCharsets.US_ASCII)
      .replace("NAME", from)
      .getBytes(charset)

  test("JDK の既定のパーサーで封筒を読む") {
    val envelope =
      parse(
        """<?xml version="1.0"?><envelope><params index="1">""" +
          """<payload-encoding>UTF-8</payload-encoding></params></envelope>"""
      )

    assertEquals(envelope.getPayloadEncoding, StandardCharsets.UTF_8.name)
  }

  test("封筒に書いた名前を、そのまま読む") {
    assertEquals(names.map(name => received(body(name))), names)
  }

  test("ASCII の文字だけで封筒を書くので、1 バイトを 1 文字と読む相手にも名前が伝わる") {
    names.foreach(name => {
      val written = body(name)
      assert(written.forall(_ >= 0), name)
      val text = String(written, StandardCharsets.ISO_8859_1)
      val start = text.indexOf("<?xml")
      val end = text.indexOf("</envelope>") + "</envelope>".length
      val xml = text.substring(start, end)
      assertEquals(parse(xml).getFrom.getName, name)
    })
  }

  test("UTF-8 で書かれた封筒を読む") {
    assertEquals(
      names.map(name => received(raw(name, StandardCharsets.UTF_8))),
      names
    )
  }

  test("前の版の JADE が 1 文字を 1 バイトで書いた封筒も、読める") {
    assertEquals(
      received(raw("café@jade", StandardCharsets.ISO_8859_1)),
      "café@jade"
    )
  }
}
