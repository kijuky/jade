import IdljPlugin.autoImport.*
import sbt.*
import sbt.Keys.*

/** src/main/resources の .idl から、idlj で Java を生成します。
  *
  * idlj はこのプラグインが依存に加えます。公開する POM には載りません。
  * バージョンは、build.sbt の実行時の glassfish-corba にそろえます。
  */
object IdljPlugin extends AutoPlugin {
  private val idljVersion = "5.0.3"

  override def requires: Plugins = sbt.plugins.JvmPlugin

  object autoImport {
    val Idlj = config("idlj").hide
    val idljGenerate =
      taskKey[Seq[File]]("Generate Java sources from .idl files")
    val idljOptions = settingKey[Seq[String]]("Options passed to idlj")
  }
  override def projectConfigurations: Seq[Configuration] = Seq(Idlj)

  override def projectSettings: Seq[Setting[?]] =
    Seq(
      libraryDependencies += "org.glassfish.corba" % "idlj" % idljVersion % Idlj,
      idljOptions := Seq("-fclient"),
      idljGenerate := Def.uncached {
        val classpath = update.value.select(configurationFilter(Idlj.name))
        val options = idljOptions.value
        val out = (Compile / sourceManaged).value / "idlj"
        IO.delete(out)
        IO.createDirectory(out)
        ((Compile / resourceDirectory).value ** "*.idl").get().foreach { idl =>
          val compiler = "com.sun.tools.corba.ee.idl.toJavaPortable.Compile"
          CodeGenerator.run(
            classpath,
            (compiler +: options) ++ Seq(
              "-td",
              out.getAbsolutePath,
              idl.getAbsolutePath
            )
          )
        }
        (out ** "*.java").get()
      },
      Compile / sourceGenerators += idljGenerate.taskValue,
      CodeGenerator.packageSources(idljGenerate, "idlj")
    )
}
