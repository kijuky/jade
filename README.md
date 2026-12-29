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
}

val directory = Files.createTempDirectory("jade")
val platform = Platform.start(port = 1099, directory = directory)
platform.start("echo", echoAgent)
```

## 由来

- ソースは [dpsframework/jade-platform](https://github.com/dpsframework/jade-platform) の [`3f503ae`](https://github.com/dpsframework/jade-platform/commit/3f503ae) から、`jade/src/main/java/jade`、`jade/src/main/java/FIPA`、`jade/src/main/java/fipa.idl`、`LICENSE` を取り込んだものです。
- 同梱されていた `org/omg` は取り込まず、[GlassFish CORBA](https://github.com/eclipse-ee4j/orb) への依存にしています。
- 画像、ヘルプの HTML、`dfproxy.inf`、文法ファイル(`.jj`)、`fipa.idl` は、`jade/src/main/java` から `jade/src/main/resources` に移しています。内容は変えていません。
- アプレット関係のクラス(`jade.AppletBoot`、`jade.tools.applet`、`jade.domain.DFGUIManagement`、DF のアプレット向けの処理)は削除しています。
- JavaCC と IDL コンパイラの生成物はリポジトリに置かず、ビルドのときに `.jj` と `fipa.idl` から生成します。
- 分割コンテナーの FrontEnd がつなぎ直したときに、BackEnd が固まったり、同じメッセージが 2 回届いたりしないように、`jade.imtp.leap.JICP.BIBEDispatcher`、`jade.imtp.leap.nio.NIOBEDispatcher`、`jade.imtp.leap.MicroStub` を変えています。
- Java 25 の既定の XML パーサーで HTTP の MTP が受信できるように、`jade.mtp.http.XMLCodec` のパーサーの作り方を変えています。
- それ以外の Java のソースは、上の削除に伴う変更と、IIOP を Java 25 で動かすための `jade.mtp.iiop.MessageTransportProtocol` の数行のほかは、取得元から変更していません。

## ビルド

道具の版は `.tool-versions` にあります。[mise](https://mise.jdx.dev/) でそろえます。

```shell
mise install
sbt package
```

## リリース

`v2.0.0` の形式のタグを push すると、GitHub Actions が [sbt-ci-release](https://github.com/sbt/sbt-ci-release) で署名して Central に公開します。**確認の操作はなく、公開した版は取り消せません。**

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
| `jade` | [GNU Lesser General Public License 2.1](LICENSE) |
| `jade-for-scala` | [Apache License 2.0](jade-for-scala/LICENSE) |

`jade-for-scala` は JADE を依存として使います。組み合わせて配るときは、JADE の LGPL の条件も満たしてください。
