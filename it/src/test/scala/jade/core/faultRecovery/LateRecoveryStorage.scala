package jade.core.faultRecovery

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 新しいコンテナーが参加するまで、前のコンテナーを呼び戻す処理を待たせます。
  *
  * もとになる `FSPersistentStorage` は、このパッケージの外からは使えません。
  */
final class LateRecoveryStorage extends FSPersistentStorage {
  private val joined = CountDownLatch(1)

  // 呼び戻す処理の最初に呼ばれます
  override def storePlatformInfo(name: String, address: String): Unit = {
    joined.await(5, TimeUnit.SECONDS)
    super.storePlatformInfo(name, address)
  }

  override def storeNode(
      name: String,
      isChild: Boolean,
      node: Array[Byte]
  ): Unit = {
    super.storeNode(name, isChild, node)
    joined.countDown()
  }
}
