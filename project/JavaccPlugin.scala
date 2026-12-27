import sbt.*
import sbt.Keys.*

/** src/main/resources の .jj から、JavaCC で Java を生成します。
  *
  * JavaCC の版は、使う側が `% Javacc` を付けた依存として指定します。
  */
object JavaccPlugin extends AutoPlugin {
  override def requires: Plugins = sbt.plugins.JvmPlugin

  object autoImport {
    // hide した構成なので、公開する POM に載りません
    val Javacc = config("javacc").hide
    val javaccGenerate = taskKey[Seq[File]]("Generate Java sources from .jj files")
  }
  import autoImport.*

  override def projectConfigurations: Seq[Configuration] = Seq(Javacc)

  override def projectSettings: Seq[Setting[?]] = Seq(
    javaccGenerate := Def.uncached {
      val classpath = update.value.select(configurationFilter(Javacc.name))
      val resources = (Compile / resourceDirectory).value
      val out = (Compile / sourceManaged).value / "javacc"
      IO.delete(out)
      (resources ** "*.jj").get().foreach { grammar =>
        val dir = IO.relativize(resources, grammar.getParentFile).fold(out)(out / _)
        IO.createDirectory(dir)
        CodeGenerator.run(classpath, Seq("javacc", s"-OUTPUT_DIRECTORY=$dir", grammar.getAbsolutePath))
      }
      (out ** "*.java").get()
    },
    Compile / sourceGenerators += javaccGenerate.taskValue,
    CodeGenerator.packageSources(javaccGenerate, "javacc")
  )
}
