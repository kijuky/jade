package io.github.kijuky.jade.wasm.common.runtime

import io.github.kijuky.jade.wasm.common.Limits
import run.endive.runtime.HostFunction as EndiveFunction
import run.endive.runtime.ImportValues
import run.endive.runtime.Instance
import run.endive.runtime.WasmFunctionHandle
import run.endive.wasm.Parser
import run.endive.wasm.WasmModule as Parsed
import run.endive.wasm.types.FunctionType
import run.endive.wasm.types.MemoryLimits
import run.endive.wasm.types.ValType
import scodec.bits.ByteVector

import scala.jdk.CollectionConverters.*

/** Java だけで書かれた [Endive](https://endive.run/) の、インタープリターを使うランタイムです。 */
object EndiveRuntime extends WasmRuntime {
  override def load(code: ByteVector): WasmModule =
    EndiveModule(Parser.parse(code.toArray))
}

private final class EndiveModule(parsed: Parsed) extends WasmModule {
  private val sections = parsed.importSection
  override val imports: Set[(String, String)] =
    Seq
      .tabulate(sections.importCount)(sections.getImport)
      .map(found => (found.module, found.name))
      .toSet

  private val exported = parsed.exportSection
  override val exports: Set[String] =
    Seq
      .tabulate(exported.exportCount)(exported.getExport)
      .map(_.name)
      .toSet

  override def instantiate(
      host: Seq[HostFunction],
      limits: Limits
  ): WasmInstance = {
    val functions = host.map(EndiveModule.function)
    val initial =
      parsed.memorySection
        .map(_.getMemory(0).limits.initialPages)
        .orElse(0)
    require(
      initial <= limits.memoryPages,
      s"needs $initial pages of memory, more than ${limits.memoryPages}"
    )
    val instance =
      Instance
        .builder(parsed)
        .withImportValues(
          ImportValues.builder.withFunctions(functions.asJava).build()
        )
        .withMemoryLimits(MemoryLimits(initial, limits.memoryPages))
        .build()
    EndiveInstance(instance)
  }
}

private object EndiveModule {
  def function(host: HostFunction): EndiveFunction = {
    val parameters = Seq.fill(host.parameters)(ValType.I32)
    val results =
      host.result match {
        case HostFunction.Result.Nothing => Nil
        case HostFunction.Result.I32     => Seq(ValType.I32)
        case HostFunction.Result.I64     => Seq(ValType.I64)
      }
    EndiveFunction(
      host.module,
      host.name,
      FunctionType.of(parameters.asJava, results.asJava),
      new WasmFunctionHandle {
        override def apply(
            instance: Instance,
            arguments: Long*
        ): Array[Long] = {
          val result =
            host.run(EndiveMemory(instance), arguments.map(_.toInt))
          if (results.isEmpty) Array.empty[Long] else Array(result)
        }
      }
    )
  }
}

private final class EndiveInstance(instance: Instance) extends WasmInstance {
  override val memory: WasmMemory = EndiveMemory(instance)

  override def call(name: String, arguments: Seq[Int]): Int =
    Option(instance.`export`(name).apply(arguments.map(_.toLong)*))
      .flatMap(_.headOption)
      .fold(0)(_.toInt)

  override def close(): Unit = {
    instance.close()
  }
}

private final class EndiveMemory(instance: Instance) extends WasmMemory {
  override def read(at: Int, length: Int): ByteVector =
    ByteVector.view(instance.memory.readBytes(at, length))

  override def write(at: Int, data: ByteVector): Unit = {
    instance.memory.write(at, data.toArray)
  }
}
