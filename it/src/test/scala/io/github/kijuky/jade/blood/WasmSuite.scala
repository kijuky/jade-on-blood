package io.github.kijuky.jade.blood

import io.github.kijuky.jade.wasm.WasmAgent
import io.github.kijuky.jade.wasm.WasmDock
import io.github.kijuky.jade.wasm.common.Admission
import io.github.kijuky.jade.wasm.common.Limits
import io.github.kijuky.jade.wasm.common.WasmHost
import io.github.kijuky.jade.wasm.common.runtime.EndiveRuntime
import io.github.kijuky.jade.common.model.PlatformName
import jade.core.AID
import munit.FunSuite
import scodec.bits.ByteVector

import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import scala.util.Using

/** WASM のエージェントが、Blood のホストと、オリジナルの JADE の間を、状態を持って行き来します。
  *
  * Blood のホストは、別の JVM の JADE のプラットフォームにつなぎます。モジュールは、JADE の側の C のものと、Blood のものの両方です。
  */
class WasmSuite extends FunSuite, WasmAgents {
  private val away = Outside("away")

  /** `home` に [[JadePlatform]] と受け入れエージェント、`away` に Blood のホストのいる 2 つのプラットフォームです。 */
  private def between(module: Path, accepting: String*)(
      name: String,
      from: String*
  )(body: (JadePlatform, WasmHost) => Unit): Unit = {
    val port = JadePlatform.freePort()
    val counter = code(module)
    val admission =
      accepting.foldLeft(Admission.none)((rules, platform) => {
        rules.allow(
          PlatformName(platform),
          counter.kind.hash,
          needs.map(_.permission)*
        )
      })
    val host =
      WasmHost(EndiveRuntime, admission, Limits.standard)(using
        Clock.systemUTC()
      )
    Using.resource(JadePlatform(outside = Some(home)))(platform => {
      platform.host("wasm-dock", WasmDock(host))
      Using.resource(Program.platform(port, away))(_ => {
        Using.resource(
          Program.example("wasm_host", port, name, module.toString +: from*)
        )(blood => {
          blood.await("ready on away")
          body(platform, host)
        })
      })
    })
  }

  modules.foreach((language, module) => {
    test(s"$language のモジュールが、JADE から Blood に移り、戻って、数え続ける") {
      between(module, "away")("-", "home")((platform, host) => {
        val agent = WasmAgent(host, code(module))
        agent.setArguments(Array("40"))
        platform.host("counter", agent)
        val (here, there) = (home.agent("counter"), away.agent("counter"))
        assertEquals(ask(platform, here, "add"), (here.getName, "count 41"))
        val leave = s"go ${away.agent("wasm-dock")}"
        assertEquals(ask(platform, here, leave), (there.getName, "arrived 41"))
        assertEquals(ask(platform, there, "add"), (there.getName, "count 42"))
        // 元の名前に送っても、移った先から返事が来る
        assertEquals(ask(platform, here, "add"), (there.getName, "count 43"))
        val back = s"go ${home.agent("wasm-dock")}"
        assertEquals(ask(platform, there, back), (here.getName, "arrived 43"))
        assertEquals(ask(platform, here, "add"), (here.getName, "count 44"))
        assertEquals(ask(platform, there, "add"), (here.getName, "count 45"))
      })
    }

    test(s"Blood で起動した $language のモジュールが、JADE に移り、戻ってくる") {
      between(module, "away")("counter", "home")((platform, _) => {
        val (here, there) = (home.agent("counter"), away.agent("counter"))
        assertEquals(ask(platform, there, "add"), (there.getName, "count 1"))
        val leave = s"go ${home.agent("wasm-dock")}"
        assertEquals(ask(platform, there, leave), (here.getName, "arrived 1"))
        assertEquals(ask(platform, here, "add"), (here.getName, "count 2"))
        val back = s"go ${away.agent("wasm-dock")}"
        assertEquals(ask(platform, here, back), (there.getName, "arrived 2"))
        assertEquals(ask(platform, there, "add"), (there.getName, "count 3"))
      })
    }
  })

  test("タイマーを使うモジュールは、JADE でも Blood でも、移った先で続ける") {
    val alarm = Path.of(System.getProperty("blood.build"), "alarm.wasm")
    between(alarm, "away")("-", "home")((platform, host) => {
      platform.host("counter", WasmAgent(host, code(alarm)))
      val (here, there) = (home.agent("counter"), away.agent("counter"))
      // 着いた通知のあとに、移った先から 2 回続けて届く
      def continuesAt(at: AID): Unit = {
        val heard = Iterator.continually(platform.next()).map(_.get)
        val arrived =
          heard.dropWhile(_.getContent != "arrived").map(_.getSender.getName)
        assertEquals(arrived.next(), at.getName)
        Seq.fill(2)(heard.next()).foreach(beat => {
          assertEquals(beat.getSender.getName, at.getName)
          assert(beat.getContent.startsWith("beat "), beat.getContent)
        })
      }
      ask(platform, here, "every 300")
      platform.tell(asking(here, s"go ${away.agent("wasm-dock")}"))
      continuesAt(there)
      platform.tell(asking(there, s"go ${home.agent("wasm-dock")}"))
      continuesAt(here)
    })
  }

  test("数 MB のモジュールも運べる") {
    val (_, module) = modules.head
    // 読み飛ばされる節を足して、大きくする
    val size = 3 * 1024 * 1024
    val section =
      ByteVector(0, 0x80 | (size & 0x7f), 0x80 | (size >> 7 & 0x7f)) ++
        ByteVector(0x80 | (size >> 14 & 0x7f), size >> 21, 1, 'x'.toInt) ++
        ByteVector.fill(size - 2)(7)
    val large = Files.createTempFile("large", ".wasm")
    Files.write(large, Files.readAllBytes(module) ++ section.toArray)
    between(large, "away")("counter", "home")((platform, _) => {
      val leave = s"go ${home.agent("wasm-dock")}"
      val moved = (home.agent("counter").getName, "arrived 0")
      assertEquals(ask(platform, away.agent("counter"), leave), moved)
    })
  }

  test("どちらの側も、許していないプラットフォームからは受け入れず、元の場所で続く") {
    val (_, module) = modules.last
    between(module)("counter")((platform, host) => {
      platform.host("counter", WasmAgent(host, code(module)))
      Seq(home -> away, away -> home).foreach((from, to) => {
        val counter = from.agent("counter")
        val stayed = "stayed 0 (reason not-allowed)"
        val leave = s"go ${to.agent("wasm-dock")}"
        assertEquals(ask(platform, counter, leave), (counter.getName, stayed))
        assertEquals(
          ask(platform, counter, "add"),
          (counter.getName, "count 1")
        )
      })
    })
  }
}
