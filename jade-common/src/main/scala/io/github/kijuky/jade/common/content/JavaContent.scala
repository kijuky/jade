package io.github.kijuky.jade.common.content

import io.github.kijuky.jade.common.model.AclMessage
import scodec.bits.ByteVector

import java.io.ByteArrayOutputStream
import java.io.ObjectOutputStream
import java.io.Serializable
import scala.reflect.ClassTag
import scala.util.Try
import scala.util.Using

/** Java のシリアライズ形式のオブジェクトを、メッセージの内容に載せます。JADE の `setContentObject` と `getContentObject` にあたります。
  *
  * 読めるのは JVM の相手だけです。どの言語の相手とも話すなら、文字列の内容を使ってください。
  */
object JavaContent {

  /** `value` を内容にしたメッセージを返します。 */
  def write(message: AclMessage, value: Serializable): AclMessage = {
    val bytes = ByteArrayOutputStream()
    Using.resource(ObjectOutputStream(bytes))(_.writeObject(value))
    message.copy(
      content = "",
      byteContent = Some(ByteVector(bytes.toByteArray))
    )
  }

  /** 内容を `A` として読みます。`allowed` のクラスだけでできていなければ、何も作らずに `Left` を返します。
    *
    * 届いたバイト列は、送信者がどのクラスのオブジェクトを作るかを選べます。信頼できる相手でも、受け取るつもりのクラスだけを渡してください。
    */
  def read[A](message: AclMessage, allowed: AllowedClasses)(using
      expected: ClassTag[A]
  ): Either[String, A] =
    message.byteContent
      .toRight("the message has no byte content")
      .flatMap(bytes => {
        Try(AllowedObjectInput.read(bytes.toArray, allowed))
          .toEither
          .left
          .map(problem => s"cannot read the object: $problem")
      })
      .flatMap(value => {
        expected
          .unapply(value)
          .toRight(s"the object is not a ${expected.runtimeClass.getName}")
      })
}
