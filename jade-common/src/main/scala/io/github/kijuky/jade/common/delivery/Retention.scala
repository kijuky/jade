package io.github.kijuky.jade.common.delivery

import java.time.Duration

/** 届かなかったメッセージを、どれだけ残すかです。JADE の `PersistentDeliveryFilter` が返す値にあたります。 */
enum Retention {

  /** 残さずに、届かなかったことを、すぐ送信者に通知します。 */
  case Discard

  /** この時間だけ残して送り直します。過ぎても届かなければ、送信者に通知します。 */
  case Within(time: Duration)

  /** 届くまで残します。 */
  case Forever
}
