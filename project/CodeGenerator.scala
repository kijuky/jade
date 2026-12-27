import sbt.*
import sbt.Keys.*

/** 生成ツールを別の JVM で動かすプラグインの、共通の処理です。 */
object CodeGenerator {
  def run(classpath: Seq[File], args: Seq[String]): Unit = {
    val path =
      classpath.map(_.getAbsolutePath).mkString(java.io.File.pathSeparator)
    val code =
      Fork.java(ForkOptions(), Seq("-Duser.language=en", "-cp", path) ++ args)
    if (code != 0) sys.error(s"code generation failed: ${args.mkString(" ")}")
  }

  /** 生成ソースを sources.jar にも入れます。sbt が入れるのは手書きのソースだけです。 */
  def packageSources(
      generate: TaskKey[Seq[File]],
      directory: String
  ): Setting[?] =
    Compile / packageSrc / mappings ++= {
      val root = ((Compile / sourceManaged).value / directory).toPath
      val converter = fileConverter.value
      generate.value.map { file =>
        converter.toVirtualFile(file.toPath) -> root.relativize(
          file.toPath
        ).toString
      }
    }
}
