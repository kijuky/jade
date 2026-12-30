package io.github.kijuky.jade

import jade.core.BaseNode
import jade.core.BaseService
import jade.core.ContainerID
import jade.core.HorizontalCommand
import jade.core.NodeDescriptor
import jade.core.PlatformManager
import jade.core.PlatformManagerImpl
import jade.core.Profile
import jade.core.ProfileImpl
import jade.core.ServiceDescriptor
import jade.imtp.leap.LEAPIMTPManager

import java.util.Vector
import java.util.concurrent.CyclicBarrier
import scala.concurrent.Await
import scala.concurrent.ExecutionContext.Implicits.*
import scala.concurrent.Future
import scala.concurrent.blocking
import scala.concurrent.duration.*

/** メインコンテナーが持つ、サービスとその提供元の表です。 */
class ServiceTableSuite extends munit.FunSuite {

  /** 名前だけのコンテナーです。 */
  private class NamedNode(name: String) extends BaseNode(name, false) {
    override def accept(command: HorizontalCommand): AnyRef = None.orNull
    override def ping(hang: Boolean): Boolean = false
    override def interrupt(): Unit = ()
    override def exit(): Unit = ()
  }

  /** 名前だけのサービスです。 */
  private class NamedService(name: String) extends BaseService {
    override def getName: String = name
  }

  /** 通信はせず、表だけを使います。 */
  private def newPlatformManager(): PlatformManagerImpl = {
    val profile = ProfileImpl(true)
    profile.setParameter(Profile.PLATFORM_ID, "test")
    val constructor =
      classOf[PlatformManagerImpl].getDeclaredConstructor(classOf[Profile])
    constructor.setAccessible(true)
    val manager = constructor.newInstance(profile)

    val imtp = classOf[PlatformManagerImpl].getDeclaredField("myIMTPManager")
    imtp.setAccessible(true)
    val localNode = classOf[LEAPIMTPManager].getDeclaredField("localNode")
    localNode.setAccessible(true)
    val newNode = localNode.getType.getConstructors.head
    newNode.setAccessible(true)
    val node = newNode.newInstance("Main-Container", true, None.orNull)
    localNode.set(imtp.get(manager), node)
    manager
  }

  test("2 つのコンテナーが同じサービスを同時に登録しても、両方が残る") {
    val manager = newPlatformManager()
    val services = (1 to 2000).map(number => s"service-$number")
    val containers = Seq("Main-Container", "BackEnd")
    val together = CyclicBarrier(containers.size)

    val registered =
      Future.traverse(containers)(container => {
        val descriptor = NodeDescriptor(NamedNode(container))
        Future(blocking(services.foreach(service => {
          together.await()
          manager.addSlice(
            ServiceDescriptor(service, NamedService(service)),
            descriptor,
            true
          )
        })))
      })
    Await.result(registered, 30.seconds)

    val lost =
      for {
        service <- services
        container <- containers
        if Option(manager.findSlice(service, container)).isEmpty
      } yield (service, container)
    assertEquals(lost, Seq.empty)
  }

  /** 参加の途中で、もう 1 つのコンテナーを待つコンテナーです。 */
  private class JoiningNode(name: String, together: CyclicBarrier)
      extends NamedNode(name) {
    override def ping(hang: Boolean): Boolean = {
      if (!hang) blocking(together.await())
      false
    }
  }

  test("名前を指定したコンテナーと、指定しないコンテナーが同時に参加しても、名前が重ならない") {
    val manager = newPlatformManager()
    val requested = Seq("Container-1", PlatformManager.NO_NAME)
    val together = CyclicBarrier(requested.size)

    val names =
      Await.result(
        Future.traverse(requested)(name => {
          val node = JoiningNode(name, together)
          val descriptor = NodeDescriptor(ContainerID(name, None.orNull), node)
          Future(manager.addNode(descriptor, Vector(), false))
        }),
        30.seconds
      )

    assertEquals(names.distinct.size, requested.size, names)
  }
}
