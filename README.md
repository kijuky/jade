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

## リリース

`v1.0.0` の形式のタグを push すると、GitHub Actions が署名して Central に公開します。公開した版は取り消せません。

リポジトリの Secrets に次の 4 つが必要です。

| 名前 | 内容 |
|---|---|
| `CENTRAL_USERNAME` | [Central Portal](https://central.sonatype.com/) の User Token のユーザー名 |
| `CENTRAL_PASSWORD` | 同じ User Token のパスワード |
| `GPG_PRIVATE_KEY` | 署名用の秘密鍵 (ASCII armor) |
| `GPG_PASSPHRASE` | その鍵のパスフレーズ |

## ライセンス

[GNU Lesser General Public License 2.1](LICENSE)
