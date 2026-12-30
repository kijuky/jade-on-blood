package io.github.kijuky.jade.blood

import munit.FunSuite

import scala.util.Using

/** Blood のホストが、起動したモジュールを、許した範囲に収めます。モジュールは、JADE の側の C のものです。 */
class WasmHostSuite extends FunSuite, WasmAgents {
  private val (_, module) = modules.head
  private val counter = home.agent("counter")

  /** `counter` の動くホストを、テストの JADE に直につなぎます。 */
  private def hosted(name: String)(
      body: (JadePlatform, Program) => Unit
  ): Unit =
    Using.resource(JadePlatform(outside = Some(home)))(platform => {
      Using.resource(
        Program.example("wasm_host", platform.port, name, module.toString)
      )(blood => {
        blood.await("ready on home")
        body(platform, blood)
      })
    })

  test("AMS に種類の名前で頼むと、引数を渡して起動する") {
    hosted("-")((platform, _) => {
      platform.createAgent("counter", code(module).kind.toString, "5")
      assert(platform.nextContent().exists(_.contains("done")))
      assertEquals(ask(platform, counter, "add"), (counter.getName, "count 6"))
    })
  }

  test("誰にでも送れるモジュールでも、AMS には送れない") {
    hosted("counter")((platform, _) => {
      val order =
        s"say (request :receiver (set ${home.agent("ams")}) :content kill)"
      val answer = (counter.getName, "forbidden 0")
      assertEquals(ask(platform, counter, order), answer)
    })
  }

  test("1 回の呼び出しで送れる数には上限があり、超えたことはモジュールに伝わる") {
    hosted("counter")((platform, _) => {
      platform.tell("counter", "flood")
      val floods = Iterator.continually(platform.nextContent(seconds = 3))
      assertEquals(floods.takeWhile(_.nonEmpty).size, 100)
      // 拒否されたときの答えは 3
      assertEquals(ask(platform, counter, "add"), (counter.getName, "count 4"))
    })
  }

  test("メモリは上限までしか増えない") {
    hosted("counter")((platform, _) => {
      val pages = "pages 256"
      assertEquals(ask(platform, counter, "eat"), (counter.getName, pages))
    })
  }

  Seq(
    "trap" -> "unreachable",
    "spin" -> "ran more than 100000000 instructions"
  ).foreach((order, reason) => {
    test(s"止まったり、命令の数の上限を超えたりしたエージェントは終わる ($order)") {
      hosted("counter")((platform, blood) => {
        platform.tell("counter", order)
        blood.await(reason)
        // 終わりかけのエージェントに届いたものは、JADE のエージェントと同じく捨てられる
        platform.awaitGone("counter")
        val (from, _) = ask(platform, counter, "add")
        assertEquals(from, "ams@home")
      })
    }
  })
}
