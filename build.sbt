import java.util.jar.{Attributes, Manifest}

val jadeVersion = "4.6.0"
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
        "LGPL-2.1",
        uri("https://www.gnu.org/licenses/old-licenses/lgpl-2.1.txt")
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

// jade 本体を除くサブプロジェクトのライセンスです。本体は、取得元の LGPL のままです
lazy val apacheLicense =
  licenses := Seq(
    License(
      "Apache-2.0",
      uri("https://www.apache.org/licenses/LICENSE-2.0.txt")
    )
  )

// .scalafix.conf の EtaExpand と ReplacePlaceholder です
ThisBuild / scalafixDependencies += "com.github.xuwei-k" %% "scalafix-rules" % "0.6.31"

lazy val root =
  project
    .in(file("."))
    .aggregate(jade, `jade-for-scala`)
    .settings(publish / skip := true)

// JADE 本体です。取得元の Java のソースをビルドします
lazy val jade =
  project
    .in(file("jade"))
    .enablePlugins(JavaccPlugin, IdljPlugin)
    .settings(
      name := s"jade-$jadeVersion",
      moduleName := s"jade-$jadeVersion",
      description := s"Unofficial redistribution of JADE (Java Agent DEvelopment Framework) $jadeVersion, originally developed by Telecom Italia. Not affiliated with or endorsed by Telecom Italia.",
      // Java だけのライブラリなので、Scala のライブラリも版の接尾辞も付けません
      scalaVersion := scala3Version,
      developers += Developer(
        "jade-team",
        "JADE Team (original author, Telecom Italia S.p.A.)",
        "",
        uri("https://jade.tilab.com/")
      ),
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
        val manifest = Manifest()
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
    .dependsOn(jade)
    .settings(
      name := "jade-for-scala",
      apacheLicense,
      description := "Idiomatic Scala 3 syntax for JADE (Java Agent DEvelopment Framework).",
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
      // JADE の Runtime は JVM に 1 つなので、テストは別の JVM で動かします
      Test / fork := true
    )
