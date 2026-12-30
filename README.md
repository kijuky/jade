# jade (unofficial)

[JADE](https://jade.tilab.com/) (Java Agent DEvelopment Framework) 4.6.0 を Maven Central から使えるようにする、**非公式**の配布です。Telecom Italia とは関係がありません。

```scala
libraryDependencies += "io.github.kijuky" % "jade-4.6.0" % "2.0.0"
```

artifactId は元の JADE の版、version はこの配布の版です。

| 版 | 必要な Java | 内容 |
|---|---|---|
| 2.x | 25 以降 | JDK 25 向けのリリースビルドです |
| 1.0.0 | 8 以降 | 公式の 4.6.0 の jar と同じ命令になるように、Java 5 向けに作ったものです |

## jade-for-scala

JADE を Scala 3 らしく書くためのライブラリです。`jade-4.6.0` に依存します。

```scala
libraryDependencies += "io.github.kijuky" %% "jade-for-scala" % "<version>"
```

```scala
import io.github.kijuky.jade.scaladsl.*

import java.nio.file.Files

val echoAgent = ScalaAgent {
  register(Service("echo", self.getLocalName))
  answer { case message @ Performative.Request(content) =>
    message.reply(Performative.Inform, content)
  }
  // どれも受け付けないメッセージは、キューに溜まり続けます。ここでは捨てます
  onUnhandled(_ => ())
}

val directory = Files.createTempDirectory("jade")
val platform = Platform.start(port = 1099, directory = directory)
platform.start("echo", echoAgent)
```

## jade-common

Pekko にも ZIO にも依存しない、メッセージの形と符号化の層です。`jade-on-pekko` と `jade-on-zio` が使うので、ふつうは直接入れなくてもかまいません。

```scala
libraryDependencies += "io.github.kijuky" %% "jade-common" % "<version>"
```

| パッケージ | 内容 |
|---|---|
| `io.github.kijuky.jade.common` | `Endpoint`、`Host`、`Port` |
| `io.github.kijuky.jade.common.model` | `AclMessage`、`AgentId` などのメッセージの形 |
| `io.github.kijuky.jade.common.acl` | FIPA ACL の文字列表現の読み書き |
| `io.github.kijuky.jade.common.http` | HTTP の MTP の封筒（XML） |
| `io.github.kijuky.jade.common.jicp` | JADE のコンテナー間の通信（JICP）の命令と符号化 |
| `io.github.kijuky.jade.common.security` | JADE-S の認証、権限、署名、暗号化 |

バイト列の内容（`AclMessage.byteContent`）は、scodec-bits の `ByteVector` です。

## jade-on-pekko

[Apache Pekko](https://pekko.apache.org/) の上で動く FIPA のプラットフォームです。JADE に依存せず、JADE のネットワークに参加することも、JADE のコンテナーが参加できるネットワークを作ることもできます。

```scala
libraryDependencies += "io.github.kijuky" %% "jade-on-pekko" % "<version>"
// IIOP を使う場合に足します
libraryDependencies += "io.github.kijuky" %% "jade-on-pekko-iiop" % "<version>"
```

```scala
import io.github.kijuky.jade.common.*
import io.github.kijuky.jade.common.model.*
import io.github.kijuky.jade.pekko.*
import org.apache.pekko.actor.typed.scaladsl.Behaviors
import java.time.Clock
import scala.concurrent.ExecutionContext.Implicits.*

given Clock = Clock.systemUTC()

val echoAgent = PekkoAgent(context => {
  Behaviors.receiveMessage[AclMessage](message => {
    context.send(message.reply(Performative.Inform, message.content))
    Behaviors.same
  })
})

PekkoPlatform.start(PlatformName("pekko"), port = Port(7779)).flatMap(platform => {
  platform.spawn(LocalName("echo"), echoAgent)
})
```

プラットフォームの作り方は次のとおりです。どれも、`spawn` と同じく `Future` を返します。

| 作り方 | 内容 |
|---|---|
| `PekkoPlatform.start(name, Port(7778))` | 1 つのコンテナーです。ほかのプラットフォームとは HTTP の MTP で通信します |
| `PekkoPlatform.join(leader)` | JADE のメインコンテナーに参加します |
| `PekkoPlatform.main(name, Port(1099))` | メインコンテナーです。JADE のコンテナーが参加できます。DF を持ちます |
| `PekkoPlatform.standby(leader, Port(1100))` | 予備のメインコンテナーです。JADE か Pekko のメインが止まると引き継ぎます |

どれも、指定が無ければ `ActorSystem` を自分で作り、閉じるときに止めます。Play Framework のように外で管理している `ActorSystem` を使う場合は、`on` で渡します。渡した `ActorSystem` は、閉じても止めません。`FrontEnds` も同じです。

```scala
PekkoPlatform.on(actorSystem).start(PlatformName("pekko"), port = Port(7779))
```

IIOP の MTP は `jade-on-pekko-iiop` にあります。依存に加えて、次のように足すと、IIOP の宛先と送受信できます。返るアドレスを相手に知らせます。

```scala
import io.github.kijuky.jade.pekko.iiop.Iiop

platform.install(Iiop.at(Endpoint.loopback(Port(7780))))
```

JADE の分割コンテナーの FrontEnd（`jade.MicroBoot`）の接続は、`FrontEnds.serve(leader, at)` で受けます。引数に `Security` を足すと TLS になります。

`leader` は参加するメインコンテナー、`at` は待ち受けで、どちらも `Endpoint(Host("host"), Port(1099))` のように書きます。

JADE-S（セキュリティのアドオン）の認証、権限、署名、暗号化も使えます。

```scala
import io.github.kijuky.jade.common.security.*
import io.github.kijuky.jade.common.security.crypto.*
import java.nio.file.Path

val realm =
  Realm(
    Authenticator.passwordFile(Path.of("passwords.txt")),
    Credentials(UserName("alice"), password),
    Policy.load(Path.of("policy.txt"))
  )
PekkoPlatform.main(
  PlatformName("net"),
  Endpoint.loopback(Port(1099)),
  Port(7778),
  100,
  Security(None, Some(sslContext), true),
  realm
)
```

権限を使うときは、コンテナー間を相互 TLS にします。そうでないと起動しません。参加するコンテナーも同じです。JADE のコンテナーには `-icps jade.imtp.leap.JICP.JICPSPeer` と鍵の設定が要ります。コンテナー間の通信の命令には呼び出し元を示す情報が無いため、接続できる相手は、権限を確かめられずに命令を送れるからです。信頼できるネットワークで平文にする場合は、`Realm` と `Login` に `Transport.Unprotected` を指定します。
権限は、**参加するコンテナーと、接続できる証明書を持つ相手をすべて信頼する**前提です。信頼できない相手は参加させないでください。証明書を持つコンテナーは、他のエージェントの名前を使えます。その名前の持ち主の権限で AMS を操作でき（停止など）、その名前の署名の証明も受けられます。

外のプラットフォームは、この前提で信頼する相手ではありません。HTTP の MTP は `Security` の `mtp` を指定しなければ平文で、接続できる相手は誰でも送れます。`platform.install` で足した IIOP の受け口には `Security` が掛からず、こちらも接続できる相手は誰でも送れます。権限を有効にしても、外のプラットフォームには、どちらの受け口からも次のことができます。

- どのエージェントにもメッセージを送れます。`send-to` の権限は、送る側のコンテナーだけで判定します。
- DF の登録、変更、解除ができます。このプラットフォームのエージェントの登録も対象です。本家の JADE の DF と同じく、依頼元を問いません。
- AMS と DF を検索して、エージェントやコンテナーの一覧を得られます。

起動、停止、中断、AMS の登録の変更、監視、MTP の追加と削除は断ります。これらを防ぐ必要がある場合は、HTTP の MTP に接続できる相手をネットワークか証明書で限り、IIOP を足しているなら、その受け口に接続できる相手もネットワークで限ってください。HTTP だけを限っても防げません。

FrontEnd の接続は、JADE と同じく `mediator-id` でコンテナーを指定して作り直せます。作り直しは認証より前に行うので、`mediator-id` を知る相手は、その FrontEnd の接続を切れます。`FrontEnds` の受け口は、信頼できるネットワークに置いてください。

参加するコンテナーは、`join` に `Login` を渡します。署名と暗号化は、`platform.useKeys(Algorithms.standard)` の後に、`context.send(message, Protection(true, true))` で送ります。JADE-S のコンテナーが署名や暗号化を使う場合は、受ける側の Pekko でも `useKeys(Algorithms.jadeS)` を呼びます。呼んでいないと、署名の付いたメッセージは配られません。

## jade-on-zio

[ZIO](https://zio.dev/) の上で動く FIPA のプラットフォームです。JADE に依存せず、HTTP の MTP で JADE や `jade-on-pekko` と通信します。符号化は `jade-common` を `jade-on-pekko` と共有しています。実験的なモジュールです。

```scala
libraryDependencies += "io.github.kijuky" %% "jade-on-zio" % "<version>"
```

エージェントは、メールボックスと状態を持つ ZIO のファイバーです。`ZioAgent` に渡す関数が返す ZIO を、エージェントのファイバーで動かします。

```scala
import io.github.kijuky.jade.common.*
import io.github.kijuky.jade.common.model.*
import io.github.kijuky.jade.zio.*
import zio.*

val echoAgent = ZioAgent(context => {
  Behaviour.cyclic(
    context
      .receive(MessageTemplate.performative(Performative.Request))
      .flatMap(message => {
        context.send(message.reply(Performative.Inform, message.content))
      })
  )
})

val program: ZIO[Scope, Throwable, AgentId] =
  ZioPlatform
    .start(PlatformName("zio"), Endpoint.loopback(Port(7779)))
    .flatMap(_.spawn(LocalName("echo"), echoAgent))
```

| JADE | jade-on-zio |
|---|---|
| `receive(MessageTemplate)` | `context.receive(template)`。合うメッセージが届くまで待ちます。合わないメッセージは残ります（STM の `retry` で待つ選択受信です） |
| `blockingReceive(template, millis)` | `context.receive(template, within)`。届かなければ `None` です |
| `CyclicBehaviour`、`TickerBehaviour`、`WakerBehaviour` | `Behaviour.cyclic`、`Behaviour.ticker`、`Behaviour.waker`。`<&>` で並べると、1 つのエージェントで同時に動きます |
| `reply-with` を付けて返事を待つ | `context.ask(message, within)` |
| エージェントの再起動 | `agent.restarting(schedule)`。メールボックスを引き継いで、`run` をやり直します |

プラットフォームは `Scope` に結ばれています。`Scope` を閉じると、すべてのエージェントが止まり、HTTP の待ち受けもやめます。居ない宛先や届かない宛先には、JADE と同じく AMS から FAILURE が返ります。`ZioPlatform.local(name)` は待ち受けないプラットフォームで、同じ JVM の中だけで使うときやテストに使います。

今できるのは、次のことです。

- 1 つのコンテナーのプラットフォームと、AMS と DF です。AMS は、エージェントの作成（`ZioAgentProvider` を実装したクラス）と停止を受けます
- HTTP の MTP です。`ZioPlatform.start(name, at, security)` で、HTTPS で待ち受け、相手の証明書も確かめます
- `ZioPlatform.join(leader)` で、JADE や `jade-on-pekko` のメインコンテナーに、JICP でコンテナーとして参加します。メインコンテナーの AMS から、エージェントの中断、再開、作成、停止と、コンテナーの終了を受けます
- JADE-S です。`join` に `Login` を渡すと、利用者を確かめるメインコンテナーに参加し、その利用者の権限で起動して送ります。署名と暗号化は、`platform.useKeys(Algorithms.standard)` の後に、`context.send(message, Protection(true, true))` で送ります
- `ZioFrontEnds.serve(leader, at)` で、JADE の分割コンテナーの FrontEnd（`jade.MicroBoot`）の接続を受けます。FrontEnd ごとに、ZIO のコンテナーとしてメインコンテナーに参加します
- `ZioPlatform.main(name, containers, http)` で、JADE や `jade-on-pekko` のコンテナーが参加できるメインコンテナーになります。AMS は、参加したコンテナーのエージェントの作成、停止、場所の問い合わせにも答えます。`realm` を渡すと JADE-S のメインコンテナーになり、参加するコンテナーの利用者を確かめます
- `ZioPlatform.standby(leader, containers, http)` で、JADE、`jade-on-pekko`、`jade-on-zio` のメインコンテナーの予備になります。メインコンテナーが応答しなくなると、`standby.takenOver` で引き継いだメインコンテナーが返ります。JADE の複製と同じく、DF の登録は引き継ぎません
- 監視の道具（RMA、Sniffer、Introspector）に、コンテナーと MTP、エージェントの誕生、中断、再開、終了、メッセージの送信と受信を知らせます

## jade-wasm、jade-on-pekko-wasm、jade-on-zio-wasm

WebAssembly で書いたエージェントを動かし、状態を持ったまま、別のプラットフォームに移します。同じモジュールが、本物の JADE、`jade-on-pekko`、`jade-on-zio` のどれでも動き、間を行き来できます。JADE 本体は変えていません。実験的なモジュールです。

```scala
// JADE で使う場合
libraryDependencies += "io.github.kijuky" %% "jade-wasm" % "<version>"
// jade-on-pekko で使う場合
libraryDependencies += "io.github.kijuky" %% "jade-on-pekko-wasm" % "<version>"
// jade-on-zio で使う場合
libraryDependencies += "io.github.kijuky" %% "jade-on-zio-wasm" % "<version>"
```

モジュールの作り方と移動の手順は、言語によらない約束として [PROTOCOL.md](jade-wasm-common/PROTOCOL.md) にあります。C で書いた例は [counter.c](jade-wasm-common/src/test/wasm/counter.c) です。

```scala
import io.github.kijuky.jade.common.model.*
import io.github.kijuky.jade.wasm.*
import io.github.kijuky.jade.wasm.common.*
import io.github.kijuky.jade.wasm.common.runtime.EndiveRuntime
import java.nio.file.Path
import java.time.Clock

given Clock = Clock.systemUTC()

val counter =
  AgentCode.read(
    "example.Counter",
    "1",
    Path.of("counter.wasm"),
    // 要る権限の申告です。書かない機能は使えません。AMS と DF には、名指しで書いたときだけ送れます
    Need.required(Permission.sendToAnyone),
    Need.optional(Permission.moveAnywhere)
  )

// 既定ではすべて断ります。受け入れる相手、モジュール、使わせる権限を足します
val admission =
  Admission.none.allow(
    PlatformName("pekko"),
    counter.kind.hash,
    Permission.sendToAnyone,
    Permission.moveAnywhere
  )

val host = WasmHost(EndiveRuntime, admission, Limits.standard)

// container は、JADE の AgentContainer です
container.acceptNewAgent("wasm-dock", WasmDock(host)).start()
container.acceptNewAgent("counter", WasmAgent(host, counter)).start()
```

`jade-on-pekko` では、同じ `WasmHost` を使って、次のように起動します。

```scala
import io.github.kijuky.jade.pekko.wasm.WasmAgents

platform.spawn(LocalName("wasm-dock"), WasmAgents.dock(platform, host))
platform.spawn(LocalName("counter"), WasmAgents.agent(host, counter))
```

`jade-on-zio` でも同じ書き方です。`WasmAgents` は `io.github.kijuky.jade.zio.wasm` にあります。

- **移動:** プラットフォームの間を、普通の ACL メッセージで移ります。通信が途中で切れても、両方で動くことも、両方から消えることもありません。プロセスが落ちたときは対象外です。
- **名前:** `counter@jade` は、移った先で `counter@pekko` になります。元の名前に届いたメッセージは、しばらく転送されます。戻ってくると、元の名前に戻ります。移る先に同じ名前のエージェントが居ると、移れません。
- **権限:** 広い権限（`*` と `@pekko`）でも、AMS と DF には送れません。`Permission.send("ams@pekko")` のように、申告と許可の両方に名指しで書きます。相手を絞った権限で別のプラットフォームに送るときは、`host.locate(PlatformName("pekko"), TransportAddress("http://..."))` で場所を教えます。
- **制限:** 1 回の呼び出しの時間と、線形メモリの大きさに上限があります。超えたエージェントだけが終わります。送信と記録は、1 回の呼び出しで 100 通と 1 MiB、1 分で 1000 通と 10 MiB までです。超えた分は断り、エージェントは続きます。値は `Limits` で変えられます。
- **create-agent:** `WasmAgents.register(host)`（`jade-wasm`）を呼ぶと、JADE の AMS の create-agent で、クラス名の代わりに `example.Counter[runtime=wasm,version=1,sha256=...]` と書いて起動できます。
- **実行環境:** Java だけで書かれた [Endive](https://endive.run/) の、インタープリターです。`WasmRuntime` を実装すると、ほかの実行環境に替えられます。

JADE の `doMove()`（同じプラットフォームの中の、コンテナー間の移動）には、まだ対応していません。

## 由来

- ソースは [dpsframework/jade-platform](https://github.com/dpsframework/jade-platform) の [`3f503ae`](https://github.com/dpsframework/jade-platform/commit/3f503ae) から、`jade/src/main/java/jade`、`jade/src/main/java/FIPA`、`jade/src/main/java/fipa.idl`、`LICENSE` を取り込んだものです。
- `LICENSE` は、jar に入る `jade/src/main/resources/META-INF/LICENSE` に移しています。内容は変えていません。
- 同梱されていた `org/omg` は取り込まず、[GlassFish CORBA](https://github.com/eclipse-ee4j/orb) への依存にしています。
- 画像、ヘルプの HTML、`dfproxy.inf`、文法ファイル(`.jj`)、`fipa.idl` は、`jade/src/main/java` から `jade/src/main/resources` に移しています。日本語の名前を読めるように変えた `ACLParser.jj` のほかは、内容は変えていません。
- アプレット関係のクラス(`jade.AppletBoot`、`jade.tools.applet`、`jade.domain.DFGUIManagement`、DF のアプレット向けの処理)は削除しています。
- JavaCC と IDL コンパイラの生成物はリポジトリに置かず、ビルドのときに `.jj` と `fipa.idl` から生成します。
- 分割コンテナーの FrontEnd がつなぎ直したときに、BackEnd が固まったり、同じメッセージが 2 回届いたりしないように、`jade.imtp.leap.JICP.BIBEDispatcher`、`jade.imtp.leap.nio.NIOBEDispatcher`、`jade.imtp.leap.MicroStub` を変えています。
- メインコンテナーの起動と分割コンテナーの BackEnd の参加が重なっても、起動が失敗しないように、`jade.core.PlatformManagerImpl` を変えています。
- 別のプラットフォームのエージェントに続けて送っても届くように、`jade.core.messaging.OutBox` を変えています。
- Java 25 の既定の XML パーサーで HTTP の MTP が受信できるように、`jade.mtp.http.XMLCodec` のパーサーの作り方を変えています。
- HTTP で別のプラットフォームとやり取りしても、日本語や、`&` などの記号を含むエージェント名が壊れないように、`jade.mtp.http.HTTPIO`、`jade.mtp.http.XMLCodec`、`jade.lang.acl.StringACLCodec`、`jade.core.messaging.OutgoingEncodingFilter`、`ACLParser.jj` を変えています。
- 同じ接続に 2 つのスレッドが同時に書いてもパケットが壊れず、FrontEnd がつないだ返事が BackEnd からのコマンドより先に届くように、`jade.imtp.leap.JICP.JICPConnection`、`jade.imtp.leap.JICP.JICPServer`、`jade.imtp.leap.nio.BEManagementService` を変えています。
- 同じ JVM で JADE を終えてすぐに次のコンテナーを起動しても、前のコンテナーの後片付けに巻き込まれないように、`jade.imtp.leap.CommandDispatcher` と `jade.imtp.leap.LEAPIMTPManager` を変えています。
- それ以外の Java のソースは、上の削除に伴う変更、IIOP を Java 25 で動かすための `jade.mtp.iiop.MessageTransportProtocol` の数行、使っている名前のエージェントの起動を手元で断る `jade.core.management.AgentManagementService` の変更と、分割コンテナーの BackEnd を作り直すときのデッドロックを直す `jade.imtp.leap.JICP.BIFEDispatcher` と `jade.imtp.leap.MicroStub` の変更のほかは、取得元から変更していません。

## ビルド

道具の版は `.tool-versions` にあります。[mise](https://mise.jdx.dev/) でそろえます。

```shell
mise install
sbt package
```

テストは 2 つに分かれています。どちらも CI で実行します。

```shell
sbt test      # 単体テスト。ネットワークも別のプロセスも使いません
sbt it/test   # 通信するテストと、本物の JADE や IIOP との結合テスト。数分かかります
```

## リリース

`v2.0.0` の形式のタグを push すると、GitHub Actions が [sbt-ci-release](https://github.com/sbt/sbt-ci-release) で署名して Central に公開します。**確認の操作はなく、公開した版は取り消せません。**

公開するのは、`jade-4.6.0`、`jade-for-scala`、`jade-common`、`jade-on-pekko`、`jade-on-pekko-iiop`、`jade-on-zio`、`jade-wasm-common`、`jade-wasm`、`jade-on-pekko-wasm`、`jade-on-zio-wasm` で、どれも同じ版です。CI は、`publishLocal` が通ることを確かめます。

リポジトリの Secrets に次の 4 つが必要です。

| 名前 | 内容 |
|---|---|
| `CENTRAL_USERNAME` | [Central Portal](https://central.sonatype.com/) の User Token のユーザー名 |
| `CENTRAL_PASSWORD` | 同じ User Token のパスワード |
| `GPG_PRIVATE_KEY` | 署名用の秘密鍵 (ASCII armor) |
| `GPG_PASSPHRASE` | その鍵のパスフレーズ |

## ライセンス

| 対象 | ライセンス |
|---|---|
| `jade`、`jade-common`、`jade-on-pekko`、`jade-on-pekko-iiop`、`jade-on-zio`、`jade-wasm-common`、`jade-wasm`、`jade-on-pekko-wasm`、`jade-on-zio-wasm` | [GNU Lesser General Public License 2.1](jade/src/main/resources/META-INF/LICENSE) |
| それ以外 | [Apache License 2.0](LICENSE) |

`jade-common` と `jade-on-pekko` は JADE に依存しませんが、JADE のソースを参照して書いた部分があるので LGPL です。`jade-on-zio` と、WASM のモジュール（`jade-wasm-common` など）は、その `jade-common` の上に作っているので LGPL です。

`jade-for-scala` は JADE を依存として使います。組み合わせて配るときは、JADE の LGPL の条件も満たしてください。
