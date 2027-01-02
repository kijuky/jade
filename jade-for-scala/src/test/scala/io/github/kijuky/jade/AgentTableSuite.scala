package io.github.kijuky.jade

import jade.core.AID
import jade.util.leap.HashMap
import jade.util.leap.Map as LeapMap

import java.lang.reflect.Method

/** メインコンテナーの表 (GADT) と、コンテナーごとの表 (LADT) です。どちらも、複数のスレッドから同時に使います。 */
class AgentTableSuite extends munit.FunSuite {

  /** 表のロックを持たずに読み書きしたら、失敗します。 */
  private class GuardedMap extends HashMap {
    private def guarded(): Unit =
      assert(Thread.holdsLock(this), "表のロックを持たずに使った")
    override def get(key: Object): Object = {
      guarded()
      super.get(key)
    }
    override def put(key: Object, value: Object): Object = {
      guarded()
      super.put(key, value)
    }
    override def remove(key: Object): Object = {
      guarded()
      super.remove(key)
    }
    override def containsKey(key: Object): Boolean = {
      guarded()
      super.containsKey(key)
    }
  }

  /** パッケージ内だけのクラスなので、リフレクションで呼びます。中身は登録しないので null で足ります。 */
  private class Table(className: String, arguments: (Class[?], AnyRef)*) {
    private val tableClass = Class.forName(className)
    private val table = {
      val constructor =
        tableClass.getDeclaredConstructor(arguments.map { case (c, _) => c }*)
      constructor.setAccessible(true)
      constructor.newInstance(arguments.map { case (_, a) => a }*)
    }
    private val agents = tableClass.getDeclaredField("agents")
    agents.setAccessible(true)
    agents.set(table, new GuardedMap: LeapMap)

    def call(name: String, parameters: AnyRef*): AnyRef = {
      val method: Method =
        tableClass.getDeclaredMethods
          .find(_.getName == name)
          .getOrElse(fail(s"$name がありません"))
      method.setAccessible(true)
      method.invoke(table, parameters*)
    }
  }

  private val tables =
    List(
      "GADT" -> (() => Table("jade.core.GADT")),
      "LADT" -> (() => Table("jade.core.LADT", Integer.TYPE -> Int.box(16)))
    )

  tables.foreach { case (name, newTable) =>
    test(s"$name は、表のロックを持って、登録、上書き、取得、削除をする") {
      val table = newTable()
      val aid = AID("a@test", AID.ISGUID)
      table.call("put", aid, None.orNull)
      table.call("put", aid, None.orNull)
      table.call("acquire", aid)
      table.call("release", aid)
      table.call("remove", aid)
    }
  }

  test("LADT の contains は、表のロックを持って調べる") {
    val table = Table("jade.core.LADT", Integer.TYPE -> Int.box(16))
    table.call("contains", AID("a@test", AID.ISGUID))
  }
}
