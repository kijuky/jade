import sbt.*

import java.util.jar.Attributes
import java.util.jar.Manifest as JarManifest

/** JADE の jar に書く、バージョンの情報です。 */
object JadeManifest {
  def of(jadeVersion: String, version: String): PackageOption = {
    val manifest = JarManifest()
    manifest.getMainAttributes.put(Attributes.Name.MANIFEST_VERSION, "1.0")
    val section = Attributes()
    section.putValue("Specification-Version", jadeVersion)
    section.putValue("Implementation-Version", version)
    section.putValue("SVN-Revision", "6869")
    section.putValue("SVN-Date", "30-11-2022 14:47:03")
    manifest.getEntries.put("Jade Informations", section)
    Package.JarManifest(manifest)
  }
}
