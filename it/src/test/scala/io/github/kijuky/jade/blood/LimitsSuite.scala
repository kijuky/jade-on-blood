package io.github.kijuky.jade.blood

import io.github.kijuky.jade.wasm.WasmAgent
import io.github.kijuky.jade.wasm.common.Admission
import io.github.kijuky.jade.wasm.common.Limits
import io.github.kijuky.jade.wasm.common.WasmHost
import io.github.kijuky.jade.wasm.common.runtime.EndiveRuntime
import munit.FunSuite
import scodec.bits.ByteVector

import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import scala.util.Using

/** 同じモジュールは、JADE のホストでも Blood のホストでも、同じ数の命令で止まります。 */
class LimitsSuite extends FunSuite, WasmAgents {

  /** `start` で 1000 回繰り返すだけのモジュールです。
    *
    * 数は、`start` に入る 1、`i32.const` と `local.set` の 2、1 回につき 5 です。
    */
  private val cost = 1L + 2 + 1000 * 5

  private val module: Path = {
    val code =
      ByteVector.fromValidHex(
        "0061736d01000000010e0360017f017f60027f7f006000000305040001010205" +
          "03010001073406066d656d6f7279020005616c6c6f6300000573746172740001" +
          "06726573756d65000207726563656976650002047361766500030a2304050041" +
          "80080b1501017f41e80721020340200241016b22020d000b0b02000b02000b"
      )
    Files.write(Files.createTempFile("start", ".wasm"), code.toArray)
  }

  Seq(cost -> true, cost - 1 -> false).foreach((limit, runs) => {
    test(s"命令の上限が $limit なら、どちらのホストでも${if (runs) "動く" else "止まる"}") {
      Using.resource(JadePlatform(outside = Some(home)))(platform => {
        val host =
          WasmHost(
            EndiveRuntime,
            Admission.none,
            Limits.standard.copy(instructions = limit)
          )(using Clock.systemUTC())
        platform.host("jade", WasmAgent(host, code(module)))
        val environment = Map("WASM_INSTRUCTIONS" -> limit.toString)
        Using.resource(
          Program.exampleIn(environment)(
            "wasm_host",
            platform.port,
            "blood",
            module.toString
          )
        )(blood => {
          if (runs) {
            blood.await("ready on home")
            Thread.sleep(500)
            Seq("jade", "blood").foreach(name => {
              assertEquals(platform.stateOf(name), Some("active"))
            })
          } else {
            blood.await(s"ran more than $limit instructions")
            Seq("jade", "blood").foreach(platform.awaitGone)
          }
        })
      })
    }
  })
}
