import sbt.*
import sbt.Keys.*

/** src/main/resources の .idl から、idlj で Java を生成します。
  *
  * idlj の版は、使う側が `% Idlj` を付けた依存として指定します。
  */
object IdljPlugin extends AutoPlugin {
  override def requires: Plugins = sbt.plugins.JvmPlugin

  object autoImport {
    val Idlj = config("idlj").hide
    val idljGenerate = taskKey[Seq[File]]("Generate Java sources from .idl files")
    val idljOptions = settingKey[Seq[String]]("Options passed to idlj")
  }
  import autoImport.*

  override def projectConfigurations: Seq[Configuration] = Seq(Idlj)

  override def projectSettings: Seq[Setting[?]] = Seq(
    idljOptions := Seq("-fclient"),
    idljGenerate := Def.uncached {
      val classpath = update.value.select(configurationFilter(Idlj.name))
      val options = idljOptions.value
      val out = (Compile / sourceManaged).value / "idlj"
      IO.delete(out)
      IO.createDirectory(out)
      ((Compile / resourceDirectory).value ** "*.idl").get().foreach { idl =>
        val compiler = "com.sun.tools.corba.ee.idl.toJavaPortable.Compile"
        CodeGenerator.run(classpath, (compiler +: options) ++ Seq("-td", out.getAbsolutePath, idl.getAbsolutePath))
      }
      (out ** "*.java").get()
    },
    Compile / sourceGenerators += idljGenerate.taskValue,
    CodeGenerator.packageSources(idljGenerate, "idlj")
  )
}
