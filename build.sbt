import java.util.jar.{Attributes, Manifest => JarManifest}

val jadeVersion = "4.6.0"
val lgpl =
  Seq(
    License(
      "LGPL-2.1",
      uri("https://www.gnu.org/licenses/old-licenses/lgpl-2.1.txt")
    )
  )
val glassfishCorbaVersion = "5.0.3"

// 版は Git のタグから決まります (sbt-ci-release)。タグ v2.0.0 なら 2.0.0 です。
inThisBuild(
  List(
    organization := "io.github.kijuky",
    organizationName := "kijuky",
    // ビルドに使った取得先を、公開する POM に載せません
    pomIncludeRepository := { _ => false },
    homepage := Some(uri("https://github.com/kijuky/jade")),
    licenses := Seq(
      License(
        "Apache-2.0",
        uri("https://www.apache.org/licenses/LICENSE-2.0.txt")
      )
    ),
    developers := List(
      Developer("kijuky", "kijuky", "", uri("https://github.com/kijuky"))
    ),
    scmInfo := Some(
      ScmInfo(
        uri("https://github.com/kijuky/jade"),
        "scm:git:https://github.com/kijuky/jade.git"
      )
    )
  )
)

// 出来上がる jar が動く Java の版です。ビルドに使う JDK (.tool-versions) とは別の指定です
val javaRelease = "25"
val scala3Version = "3.10.1"
val pekkoVersion = "2.0.0"
val pekkoHttpVersion = "2.0.1"
val parserCombinatorsVersion = "2.5.0"
val scodecVersion = "2.3.3"
// Pekko が使う slf4j-api と同じ版にします
val slf4jVersion = "2.0.20"

// Scala のサブプロジェクトで共通の設定です
lazy val scala3Settings =
  Seq(
    scalaVersion := scala3Version,
    scalacOptions ++= Seq(
      "-java-output-version",
      javaRelease,
      "-no-indent",
      "-old-syntax",
      "-deprecation",
      "-feature",
      "-Werror",
      "-Wunused:all"
    ),
    semanticdbEnabled := true,
    libraryDependencies += "org.scalameta" %% "munit" % "1.3.7" % Test,
    // JADE の Runtime は JVM に 1 つなので、テストは別の JVM で、スイートを 1 つずつ動かします
    // 失敗したテストだけを表示します
    // テストは、成功すれば静かに終わります。ログは target の下のファイルに出します
    Test / testOptions += Tests.Argument(TestFrameworks.MUnit, "--log=failure"),
    Test / javaOptions ++= Seq(
      "--sun-misc-unsafe-memory-access=allow",
      "-Dpekko.stdout-loglevel=OFF",
      s"-Dorg.slf4j.simpleLogger.logFile=${(ThisBuild / baseDirectory).value}/target/test-${name.value}.log"
    ),
    Test / fork := true,
    Test / testForkedParallel := false
  )

// Scala で書いたモジュールです。JADE を参照して書いた部分があるか、その上に作るので、JADE と同じ LGPL です
def lgplModule(id: String): Project =
  Project(id, file(id)).settings(scala3Settings, name := id, licenses := lgpl)

// .scalafix.conf の EtaExpand と ReplacePlaceholder です
ThisBuild / scalafixDependencies += "com.github.xuwei-k" %% "scalafix-rules" % "0.6.31"

lazy val root =
  project
    .in(file("."))
    // JADE と、実行環境によらない部分です
    .aggregate(jade, `jade-for-scala`, `jade-common`)
    // 実行環境ごとのプラットフォームです
    .aggregate(`jade-on-pekko`, `jade-on-pekko-iiop`, `jade-on-zio`)
    .settings(publish / skip := true)

// JADE 本体です。取得元の Java のソースをビルドします
lazy val jade =
  project
    .in(file("jade"))
    .enablePlugins(JavaccPlugin, IdljPlugin)
    .settings(
      name := s"jade-$jadeVersion",
      moduleName := s"jade-$jadeVersion",
      // この jar の POM に書くライセンスです。中身は取得元の JADE なので、LGPL のままです
      licenses := lgpl,
      description := s"Unofficial redistribution of JADE (Java Agent DEvelopment Framework) $jadeVersion, originally developed by Telecom Italia. Not affiliated with or endorsed by Telecom Italia.",
      developers += Developer(
        "jade-team",
        "JADE Team (original author, Telecom Italia S.p.A.)",
        "",
        uri("https://jade.tilab.com/")
      ),
      // Java だけのライブラリなので、Scala のライブラリも版の接尾辞も付けません
      autoScalaLibrary := false,
      crossPaths := false,
      libraryDependencies ++= Seq(
        "org.glassfish.corba" % "glassfish-corba-omgapi" % glassfishCorbaVersion,
        "org.glassfish.corba" % "glassfish-corba-orb" % glassfishCorbaVersion,
        // ORB が使う gmbal の実装です。IIOP の起動に要ります
        "org.glassfish.gmbal" % "gmbal" % "4.1.2",
        "commons-codec" % "commons-codec" % "1.23.0",
        "com.toedter" % "jcalendar" % "1.4"
      ),
      Compile / javacOptions := Seq(
        "--release",
        javaRelease,
        "-encoding",
        "UTF-8",
        "-nowarn"
      ),
      // 元の Javadoc コメントは直さないので、lint は切ります
      Compile / doc / javacOptions := Seq(
        "--release",
        javaRelease,
        "-encoding",
        "UTF-8",
        "-Xdoclint:none",
        "-quiet",
        "-notimestamp"
      ),
      // -oldImplBase は、jade.mtp.iiop が継承する _MTSImplBase を生成します
      idljOptions := Seq("-fall", "-oldImplBase"),
      // jade.core.VersionManager がこの節を読みます
      Compile / packageBin / packageOptions += {
        val manifest = JarManifest()
        manifest.getMainAttributes.put(Attributes.Name.MANIFEST_VERSION, "1.0")
        val section = Attributes()
        section.putValue("Specification-Version", jadeVersion)
        section.putValue("Implementation-Version", version.value)
        section.putValue("SVN-Revision", "6869")
        section.putValue("SVN-Date", "30-11-2022 14:47:03")
        manifest.getEntries.put("Jade Informations", section)
        Package.JarManifest(manifest)
      }
    )

// JADE を Scala 3 らしく書くためのライブラリです
lazy val `jade-for-scala` =
  project
    .in(file("jade-for-scala"))
    .dependsOn(jade % "compile->compile;test->test")
    .settings(
      scala3Settings,
      name := "jade-for-scala",
      description := "Idiomatic Scala 3 syntax for JADE (Java Agent DEvelopment Framework)."
    )

// Pekko にも ZIO にも依存しない、メッセージの形と符号化です。
// ACL、HTTP の MTP の封筒、JICP、JADE-S の暗号を、どの実行環境の版からも使えるようにします
lazy val `jade-common` =
  lgplModule("jade-common")
    .settings(
      description := "Runtime-independent FIPA ACL, envelope, JICP and JADE-S codecs shared by jade-on-pekko and jade-on-zio.",
      libraryDependencies ++= Seq(
        "org.scala-lang.modules" %% "scala-parser-combinators" % parserCombinatorsVersion,
        "org.scodec" %% "scodec-core" % scodecVersion
      )
    )

// JADE に依存しない、Pekko の上のプラットフォームです。JADE はテストで相手役にするだけです
lazy val `jade-on-pekko` =
  lgplModule("jade-on-pekko")
    .dependsOn(`jade-common` % "compile->compile;test->test")
    .settings(
      description := "A FIPA agent platform on Apache Pekko that interoperates with JADE.",
      libraryDependencies ++= Seq(
        "org.apache.pekko" %% "pekko-actor-typed" % pekkoVersion,
        "org.apache.pekko" %% "pekko-stream" % pekkoVersion,
        "org.apache.pekko" %% "pekko-http" % pekkoHttpVersion,
        // テストで Pekko の警告を出力します。出力先が無いと、警告は捨てられます
        "org.slf4j" % "slf4j-simple" % slf4jVersion % Test
      )
    )

// jade-on-pekko に足す IIOP の MTP です。ORB の依存を、使う人だけに入れます
lazy val `jade-on-pekko-iiop` =
  lgplModule("jade-on-pekko-iiop")
    .enablePlugins(IdljPlugin)
    .dependsOn(`jade-on-pekko` % "compile->compile;test->test")
    .settings(
      description := "FIPA IIOP message transport for jade-on-pekko.",
      libraryDependencies ++= Seq(
        "org.glassfish.corba" % "glassfish-corba-omgapi" % glassfishCorbaVersion,
        "org.glassfish.corba" % "glassfish-corba-orb" % glassfishCorbaVersion,
        // ORB が使う gmbal の実装です。IIOP の起動に要ります
        "org.glassfish.gmbal" % "gmbal" % "4.1.2"
      ),
      // JADE の jar の FIPA.* とぶつからないように、生成する型のパッケージを移します。
      // 通信で使う型の名前は変わりません
      idljOptions := Seq(
        "-fall",
        "-oldImplBase",
        "-pkgPrefix",
        "FIPA",
        "io.github.kijuky.jade.pekko.iiop.wire"
      )
    )

// JADE に依存しない、ZIO の上のプラットフォームです。符号化は jade-common を Pekko 版と共有します
lazy val `jade-on-zio` =
  lgplModule("jade-on-zio")
    .dependsOn(`jade-common` % "compile->compile;test->test")
    .settings(
      description := "A FIPA agent platform on ZIO that interoperates with JADE.",
      libraryDependencies ++= Seq(
        "dev.zio" %% "zio" % "2.1.28",
        "dev.zio" %% "zio-http" % "3.12.1"
      )
    )

// 本物の JADE や IIOP との通信を確かめる結合テストです。`sbt it/test` で動かします。
// 別の JVM を起動して時間がかかるので、root には含めません
lazy val it =
  project
    .in(file("it"))
    .dependsOn(
      `jade-for-scala` % "compile->compile;test->test",
      `jade-on-pekko` % "compile->compile;test->test",
      `jade-on-pekko-iiop` % "compile->compile;test->test",
      `jade-on-zio` % "compile->compile;test->test"
    )
    .settings(
      scala3Settings,
      name := "jade-it",
      publish / skip := true
    )
