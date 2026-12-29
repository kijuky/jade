package io.github.kijuky.jade.scaladsl

import jade.mtp.http.XMLCodec

import java.io.StringReader
import java.nio.charset.StandardCharsets
import javax.xml.parsers.SAXParserFactory

/** HTTP の MTP が、JDK の既定の XML パーサーで封筒を読めることを確かめます。 */
class HttpEnvelopeSuite extends munit.FunSuite {
  test("JDK の既定のパーサーで封筒を読む") {
    // HTTPServer は、指定が無ければ既定のパーサーのクラス名を XMLCodec に渡します
    val reader = SAXParserFactory.newInstance().newSAXParser().getXMLReader
    val envelope =
      XMLCodec(reader.getClass.getName).parse(
        StringReader(
          """<?xml version="1.0"?><envelope><params index="1">""" +
            """<payload-encoding>UTF-8</payload-encoding></params></envelope>"""
        )
      )

    assertEquals(envelope.getPayloadEncoding, StandardCharsets.UTF_8.name)
  }
}
