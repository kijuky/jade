package io.github.kijuky.jade.zio

import io.github.kijuky.jade.common.local.PlatformEvent
import io.github.kijuky.jade.common.model.AclMessage
import io.github.kijuky.jade.common.model.AgentId
import io.github.kijuky.jade.common.model.ReplyId
import io.github.kijuky.jade.common.security.crypto.Protection
import zio.Duration
import zio.Random
import zio.UIO
import zio.ZIO

/** エージェントが、自分の ID を知り、メッセージを送り、受け取るためのものです。 */
final class AgentContext private[zio] (
    val id: AgentId,
    mailbox: Mailbox,
    route: (AclMessage, Protection) => UIO[Unit],
    observer: Observer
) {

  /** 自分を送り主にして、すべての宛先に送ります。届かなかった宛先は、JADE と同じく AMS の FAILURE で知らせます。 */
  def send(message: AclMessage): UIO[Unit] =
    send(message, Protection.none)

  /** 署名や暗号化をして送ります。[[ZioPlatform.useKeys]] を済ませてから使います。 */
  def send(message: AclMessage, protection: Protection): UIO[Unit] =
    route(message.copy(sender = Some(id)), protection)

  /** 次のメッセージを受け取ります。届くまで待ちます。 */
  def receive: UIO[AclMessage] =
    receive(MessageTemplate.any)

  /** `template` に合うメッセージを受け取ります。合わないメッセージは、メールボックスに残ります。 */
  def receive(template: MessageTemplate): UIO[AclMessage] =
    mailbox.take(template).tap(received)

  /** `within` のあいだに届かなければ `None` です。 */
  def receive(
      template: MessageTemplate,
      within: Duration
  ): UIO[Option[AclMessage]] =
    mailbox.take(template, within).tap(ZIO.foreachDiscard(_)(received))

  /** 待たずに受け取ります。合うメッセージが無ければ `None` です。 */
  def poll(template: MessageTemplate): UIO[Option[AclMessage]] =
    mailbox.poll(template).tap(ZIO.foreachDiscard(_)(received))

  // Introspector がエージェントを見ていれば、受け取ったことを知らせます
  private def received(message: AclMessage): UIO[Unit] =
    observer.observed(PlatformEvent.MessageReceived(message, id), message)

  /** `reply-with` を付けて送り、その返信を待ちます。`within` のあいだに返らなければ `None` です。 */
  def ask(message: AclMessage, within: Duration): UIO[Option[AclMessage]] =
    Random.nextUUID.flatMap(uuid => {
      val replyWith = ReplyId(s"${id.localName}-$uuid")
      send(message.copy(replyWith = replyWith)) *>
        receive(MessageTemplate.inReplyTo(replyWith), within)
    })

  /** 自分のメールボックスに入れます。時間切れの知らせなど、自分あての知らせに使います。 */
  private[zio] def remind(message: AclMessage): UIO[Unit] =
    mailbox.offer(message)
}
