package io.github.kijuky.jade.wasm.common.runtime

import io.github.kijuky.jade.wasm.common.Limits
import scodec.bits.ByteVector

/** WASM の実行環境です。モジュールの読み込み方と動かし方だけを、ここで切り替えます。
  *
  * どの呼び出しも、問題があれば例外を投げてかまいません。時間の上限は呼ぶ側が見張り、過ぎると、動かしているスレッドに割り込みます。
  */
trait WasmRuntime {
  def load(code: ByteVector): WasmModule
}

/** 読み込んだモジュールです。ここから、エージェントごとに実体を作ります。 */
trait WasmModule {

  /** 取り込むものの、モジュール名と名前です。 */
  def imports: Set[(String, String)]

  /** 公開するものの名前です。 */
  def exports: Set[String]

  /** @param host モジュールに渡す関数です。取り込まない関数が混ざっていてもかまいません */
  def instantiate(host: Seq[HostFunction], limits: Limits): WasmInstance
}

/** モジュールの実体です。同時に 2 つのスレッドからは使いません。 */
trait WasmInstance extends AutoCloseable {
  def memory: WasmMemory

  /** 公開された関数を、`i32` の引数で呼びます。値を返さない関数なら 0 です。 */
  def call(name: String, arguments: Seq[Int]): Int
}

/** 線形メモリです。範囲の外を指すと例外になります。 */
trait WasmMemory {
  def read(at: Int, length: Int): ByteVector

  def write(at: Int, data: ByteVector): Unit
}

/** モジュールに渡す関数です。引数はすべて `i32` です。 */
final case class HostFunction(
    module: String,
    name: String,
    parameters: Int,
    result: HostFunction.Result,
    run: (WasmMemory, Seq[Int]) => Long
)

object HostFunction {

  /** 返す値の型です。 */
  enum Result {
    case Nothing, I32, I64
  }
}
