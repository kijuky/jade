package io.github.kijuky.jade.common.content

import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.Performative
import scodec.bits.ByteVector

import java.io.ByteArrayOutputStream
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.io.Serializable
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.ArrayList as JArrayList
import java.util.HashSet as JHashSet
import java.util.List as JList
import java.util.concurrent.atomic.AtomicInteger

/** 許可していないクラスを、初期化も読み込みもしないことを確かめるための回数です。 */
private object Touched {
  val count: AtomicInteger = AtomicInteger()
}

private class Animal(val name: String) extends Serializable

private class Dog(name: String, val toys: Array[Array[Int]])
    extends Animal(name)

private class Trap extends Serializable {
  private def readObject(in: ObjectInputStream): Unit = {
    in.defaultReadObject()
    Touched.count.incrementAndGet()
    ()
  }
}

private class Silent extends InvocationHandler with Serializable {
  override def invoke(
      proxy: AnyRef,
      method: Method,
      arguments: Array[AnyRef]
  ): AnyRef =
    throw UnsupportedOperationException()
}

class JavaContentSuite extends munit.FunSuite {
  private def carrying(value: Serializable): AclMessage =
    JavaContent.write(AclMessage(Performative.Inform), value)

  test("許可したクラスのオブジェクトを、親クラスの部分も含めて読む") {
    val dog = Dog("pochi", Array(Array(1, 2), Array(3)))
    val read =
      JavaContent.read[Dog](carrying(dog), AllowedClasses(classOf[Dog]))

    assertEquals(
      read.map(got => (got.name, got.toys.map(_.toSeq).toSeq)),
      Right(("pochi", Seq(Seq(1, 2), Seq(3))))
    )
  }

  test("文字列、数値と、その配列は、許可しなくても読む") {
    val none = AllowedClasses()

    assertEquals(JavaContent.read[String](carrying("a"), none), Right("a"))
    assertEquals(
      JavaContent.read[Integer](carrying(Integer.valueOf(1)), none),
      Right(Integer.valueOf(1))
    )
    assertEquals(
      JavaContent
        .read[Array[String]](carrying(Array("a", "b")), none)
        .map(_.toSeq),
      Right(Seq("a", "b"))
    )
  }

  test("許可していないクラスは、入れ物の中にあっても戻さない") {
    val box = JArrayList(JList.of[Serializable]("a", Trap()))
    val read =
      JavaContent.read[JArrayList[?]](
        carrying(box),
        AllowedClasses(classOf[JArrayList[?]])
      )

    assert(read.left.exists(_.contains("Trap")), read)
    assertEquals(Touched.count.get(), 0)
  }

  test("動的なプロキシと、深すぎる入れ子は戻さない") {
    val proxy =
      Proxy.newProxyInstance(
        getClass.getClassLoader,
        Array(classOf[Runnable], classOf[Serializable]),
        Silent()
      )
    val nested =
      Iterator
        .iterate(JHashSet[AnyRef]())(inner => {
          val outer = JHashSet[AnyRef]()
          outer.add(inner)
          outer
        })
        .drop(30)
        .next()
    val sets = AllowedClasses(classOf[JHashSet[?]])

    proxy match {
      case value: Serializable =>
        assert(JavaContent.read[AnyRef](carrying(value), sets).isLeft)
    }
    assert(JavaContent.read[AnyRef](carrying(nested), sets).isLeft)
    assert(
      JavaContent.read[AnyRef](carrying(nested), sets.nesting(100)).isRight
    )
  }

  test("書いてある長さだけの配列を、確保しない") {
    val bytes = ByteArrayOutputStream()
    ObjectOutputStream(bytes).writeObject(Array.ofDim[Byte](0))
    val written = bytes.toByteArray
    // 最後の 4 バイトが配列の長さです
    val huge = written.dropRight(4) ++ Array[Byte](0x7f, 0, 0, 0)
    val message =
      AclMessage(Performative.Inform)
        .copy(byteContent = Some(ByteVector(huge)))

    val read = JavaContent.read[Array[Byte]](message, AllowedClasses())
    assert(read.left.exists(_.contains("REJECTED")), read)
  }

  test("別の型や、バイト列でない内容は、理由を返す") {
    assertEquals(
      JavaContent.read[Integer](carrying("a"), AllowedClasses()),
      Left("the object is not a java.lang.Integer")
    )
    assertEquals(
      JavaContent
        .read[String](AclMessage(Performative.Inform), AllowedClasses()),
      Left("the message has no byte content")
    )
  }
}
