package io.github.kijuky.jade.common.security

/** 権限を確かめるときの、コンテナー間の通信の条件です。
  *
  * コンテナー間の通信 (JICP) の命令には、呼び出し元を示す情報がありません。相手を限るには、相互 TLS が要ります。
  */
enum Transport {

  /** TLS にして、接続してくる相手にも証明書を求めます。 */
  case MutualTls

  /** 条件を付けません。信頼できるネットワークでだけ使います。接続できる相手は、権限を確かめずに命令を送れます。 */
  case Unprotected
}

/** 権限を確かめるメインコンテナーの設定です。
  *
  * @param authenticator 参加するコンテナーの利用者を確かめます
  * @param owner メインコンテナーの持ち主です
  * @param policy プラットフォーム全体の方針です
  * @param transport コンテナー間の通信の条件です
  */
final case class Realm(
    authenticator: Authenticator,
    owner: Credentials,
    policy: Policy,
    transport: Transport
)

object Realm {

  /** 相互 TLS でだけ起動します。 */
  def apply(
      authenticator: Authenticator,
      owner: Credentials,
      policy: Policy
  ): Realm =
    Realm(authenticator, owner, policy, Transport.MutualTls)
}

/** 権限を確かめるプラットフォームに参加するコンテナーの設定です。
  *
  * @param credentials このコンテナーの持ち主です
  * @param policy このコンテナーだけの方針です
  * @param transport コンテナー間の通信の条件です
  */
final case class Login(
    credentials: Credentials,
    policy: Policy,
    transport: Transport
)

object Login {

  /** 相互 TLS でだけ参加します。 */
  def apply(credentials: Credentials, policy: Policy): Login =
    Login(credentials, policy, Transport.MutualTls)
}
