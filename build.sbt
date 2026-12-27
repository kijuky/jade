import java.util.jar.{Attributes, Manifest}

val jadeVersion = "4.6.0"
val glassfishCorbaVersion = "4.2.4"

// 版は Git のタグから決まります (sbt-ci-release)。タグ v2.0.0 なら 2.0.0 です。
inThisBuild(
  List(
    organization := "io.github.kijuky",
    organizationName := "kijuky",
    // ビルドに使った取得先を、公開する POM に載せません
    pomIncludeRepository := { _ => false },
    homepage := Some(uri("https://github.com/kijuky/jade")),
    licenses := Seq(License("LGPL-2.1", uri("https://www.gnu.org/licenses/old-licenses/lgpl-2.1.txt"))),
    developers := List(
      Developer("jade-team", "JADE Team (original author, Telecom Italia S.p.A.)", "", uri("https://jade.tilab.com/")),
      Developer("kijuky", "kijuky (packager)", "", uri("https://github.com/kijuky"))
    ),
    scmInfo := Some(
      ScmInfo(uri("https://github.com/kijuky/jade"), "scm:git:https://github.com/kijuky/jade.git")
    )
  )
)

lazy val root = (project in file("."))
  .settings(
    name := s"jade-$jadeVersion",
    moduleName := s"jade-$jadeVersion",
    description := s"Unofficial redistribution of JADE (Java Agent DEvelopment Framework) $jadeVersion, originally developed by Telecom Italia. Not affiliated with or endorsed by Telecom Italia.",
    // Java だけのライブラリなので、Scala のライブラリも版の接尾辞も付けません
    scalaVersion := "3.10.1",
    autoScalaLibrary := false,
    crossPaths := false,
    libraryDependencies ++= Seq(
      "org.glassfish.corba" % "glassfish-corba-omgapi" % glassfishCorbaVersion,
      "org.glassfish.corba" % "glassfish-corba-orb" % glassfishCorbaVersion,
      "commons-codec" % "commons-codec" % "1.23.0",
      "com.toedter" % "jcalendar" % "1.4"
    ),
    // 元のソースは ISO-8859-1 です
    Compile / javacOptions := Seq("--release", "25", "-encoding", "ISO-8859-1", "-nowarn"),
    // 元の Javadoc コメントは直さないので、lint は切ります
    Compile / doc / javacOptions := Seq("--release", "25", "-encoding", "ISO-8859-1", "-Xdoclint:none", "-quiet", "-notimestamp"),
    // 画像などの資源はソースと同じフォルダにあるので、.java 以外をコピーして jar に入れます。
    // ソースのフォルダを資源のフォルダに指定すると、.java まで jar に入ります
    Compile / resourceGenerators += Def.task {
      val source = (Compile / javaSource).value
      val out = (Compile / resourceManaged).value
      val files = (source ** (-DirectoryFilter && -"*.java" && -"package.html")).get()
      val pairs = files.pair(Path.rebase(source, out)) :+
        (baseDirectory.value / "LICENSE" -> out / "META-INF" / "LICENSE")
      IO.copy(pairs).toSeq
    }.taskValue,
    // jade.core.VersionManager がこの節を読みます
    Compile / packageBin / packageOptions += {
      val manifest = new Manifest()
      manifest.getMainAttributes.put(Attributes.Name.MANIFEST_VERSION, "1.0")
      val section = new Attributes()
      section.putValue("Specification-Version", jadeVersion)
      section.putValue("Implementation-Version", version.value)
      section.putValue("SVN-Revision", "6869")
      section.putValue("SVN-Date", "30-11-2022 14:47:03")
      manifest.getEntries.put("Jade Informations", section)
      Package.JarManifest(manifest)
    }
  )
