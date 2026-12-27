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

// JavaCC と idlj はビルドのときだけ使います。hide した構成なので POM に載りません
lazy val Codegen = config("codegen").hide

// src/main/resources の .jj と fipa.idl から Java を生成します
lazy val generateParsers = taskKey[Seq[File]]("Generate Java sources with JavaCC")
lazy val generateFipa = taskKey[Seq[File]]("Generate the FIPA package from fipa.idl")

def runTool(classpath: Seq[File], args: Seq[String]): Unit = {
  val options = Seq("-Duser.language=en", "-cp", classpath.map(_.getAbsolutePath).mkString(java.io.File.pathSeparator))
  val code = Fork.java(ForkOptions(), options ++ args)
  if (code != 0) sys.error(s"code generation failed: ${args.mkString(" ")}")
}

lazy val root = (project in file("."))
  .configs(Codegen)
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
      // ORB が使う gmbal の実装です。IIOP の起動に要ります
      "org.glassfish.gmbal" % "gmbal" % "4.1.2",
      "commons-codec" % "commons-codec" % "1.23.0",
      "com.toedter" % "jcalendar" % "1.4",
      "net.java.dev.javacc" % "javacc" % "7.0.13" % Codegen,
      "org.glassfish.corba" % "idlj" % glassfishCorbaVersion % Codegen
    ),
    Compile / javacOptions := Seq("--release", "25", "-encoding", "UTF-8", "-nowarn"),
    // 元の Javadoc コメントは直さないので、lint は切ります
    Compile / doc / javacOptions := Seq("--release", "25", "-encoding", "UTF-8", "-Xdoclint:none", "-quiet", "-notimestamp"),
    generateParsers := Def.uncached {
      val classpath = update.value.select(configurationFilter(Codegen.name))
      val resources = (Compile / resourceDirectory).value
      val out = (Compile / sourceManaged).value / "javacc"
      IO.delete(out)
      Seq("jade/lang/acl/ACLParser", "jade/content/lang/sl/SLParser", "jade/content/lang/sl/ExtendedSLParser").foreach { grammar =>
        val dir = out / grammar.substring(0, grammar.lastIndexOf('/'))
        IO.createDirectory(dir)
        runTool(classpath, Seq("javacc", s"-OUTPUT_DIRECTORY=$dir", (resources / s"$grammar.jj").getAbsolutePath))
      }
      (out ** "*.java").get()
    },
    generateFipa := Def.uncached {
      val classpath = update.value.select(configurationFilter(Codegen.name))
      val idl = (Compile / resourceDirectory).value / "fipa.idl"
      val out = (Compile / sourceManaged).value / "idl"
      IO.delete(out)
      IO.createDirectory(out)
      // -oldImplBase は、jade.mtp.iiop が継承する _MTSImplBase を生成します
      runTool(classpath, Seq("com.sun.tools.corba.ee.idl.toJavaPortable.Compile", "-fall", "-oldImplBase", "-td", out.getAbsolutePath, idl.getAbsolutePath))
      (out ** "*.java").get()
    },
    Compile / sourceGenerators += generateParsers.taskValue,
    Compile / sourceGenerators += generateFipa.taskValue,
    // sources.jar にも生成した .java を入れます
    Compile / packageSrc / mappings ++= {
      val root = (Compile / sourceManaged).value
      val converter = fileConverter.value
      (generateParsers.value ++ generateFipa.value).map { file =>
        val path = root.toPath.relativize(file.toPath).toString
        converter.toVirtualFile(file.toPath) -> path.substring(path.indexOf('/') + 1)
      }
    },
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
