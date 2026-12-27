# jade (unofficial)

[JADE](https://jade.tilab.com/) (Java Agent DEvelopment Framework) 4.6.0 を Maven Central から使えるようにする、**非公式**の配布です。Telecom Italia とは関係がありません。

```scala
libraryDependencies += "io.github.kijuky" % "jade-4.6.0" % "1.0.0"
```

artifactId は元の JADE の版、version はこの配布の版です。

## 由来

- ソースは [dpsframework/jade-platform](https://github.com/dpsframework/jade-platform) の [`3f503ae`](https://github.com/dpsframework/jade-platform/commit/3f503ae) から、`src/main/java/jade`、`src/main/java/FIPA`、`src/main/java/fipa.idl`、`LICENSE` を取り込んだものです。
- 同梱されていた `org/omg` は取り込まず、[GlassFish CORBA](https://github.com/eclipse-ee4j/orb) への依存にしています。
- Java のソースは変更していません。このリポジトリでの変更は Git の履歴で確認できます。

## ビルド

JDK 8 (CI は Zulu) でビルドします (`mvn verify`)。公式の jar に合わせて、Java 5 向けのクラスを作るためです。実行は Java 8 以降で確認しています。

## 公式の jar との比較

公式の 4.6.0 の jar と、命令列を比べた結果です。定数プールの番号、ローカル変数の番号、分岐の飛び先は比較していません。

- Zulu の JDK 8 でビルドすると、共通する 1855 クラスのすべてで一致します。
- 公式の jar にだけある RMI の Stub と Skel の 4 クラスは、含めていません。

## リリース

`v1.0.0` の形式のタグを push すると、GitHub Actions が署名して Central にアップロードし、検証します。検証が通ったら、[Central Portal の Deployments](https://central.sonatype.com/publishing/deployments) で **Publish** を押すと公開されます。公開した版は取り消せません。公開しない場合は **Drop** で破棄できます。

リポジトリの Secrets に次の 4 つが必要です。

| 名前 | 内容 |
|---|---|
| `CENTRAL_USERNAME` | [Central Portal](https://central.sonatype.com/) の User Token のユーザー名 |
| `CENTRAL_PASSWORD` | 同じ User Token のパスワード |
| `GPG_PRIVATE_KEY` | 署名用の秘密鍵 (ASCII armor) |
| `GPG_PASSPHRASE` | その鍵のパスフレーズ |

## ライセンス

[GNU Lesser General Public License 2.1](LICENSE)
