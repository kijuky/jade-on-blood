package io.github.kijuky.jade.blood

import io.github.kijuky.jade.common.model.PlatformName
import io.github.kijuky.jade.wasm.WasmAgent
import io.github.kijuky.jade.wasm.WasmDock
import io.github.kijuky.jade.wasm.common.Admission
import io.github.kijuky.jade.wasm.common.Limits
import io.github.kijuky.jade.wasm.common.WasmHost
import io.github.kijuky.jade.wasm.common.runtime.EndiveRuntime
import jade.core.AID
import munit.FunSuite

import java.time.Clock
import scala.concurrent.duration.*
import scala.util.Using

/** WASM のエージェントが移る途中で、Blood のホストを強制終了し、起動し直します。残すことの、すべての直前と直後で試します。 */
class WasmCrashSuite extends FunSuite, WasmHosts {
  override val munitTimeout: Duration = 3.minutes

  private val away = Outside("away")
  private val module = modules.last._2

  private def local(desk: JadeDesk, name: String) =
    AID(s"$name@${desk.platform}", AID.ISGUID)

  /** `home` に JADE の受け入れエージェントが、`away` に Blood のホストのつながる JADE がいます。 */
  private def between(body: (JadePlatform, WasmHost, Crashes) => Unit): Unit = {
    val port = JadePlatform.freePort()
    val counter = code(module)
    val admission =
      Admission.none.allow(
        PlatformName("away"),
        counter.kind.hash,
        needs.map(_.permission)*
      )
    val limits =
      Limits.standard.copy(answer = 4.seconds, resend = 300.millis)
    val host =
      WasmHost(EndiveRuntime, admission, limits)(using Clock.systemUTC())
    Using.resource(JadePlatform(outside = Some(home)))(platform => {
      platform.host("wasm-dock", WasmDock(host))
      Using.resource(Program.platform(port, away))(_ => {
        body(platform, host, Crashes(platform, port, module, Seq("home")))
      })
    })
  }

  test("JADE から移ってくる途中で落ちても、1 つだけが続ける") {
    between((platform, host, crashes) => {
      crashes.run(starting = false)(
        name => Seq(home.agent(name), away.agent(name)),
        dock => s"go ${away.agent(dock)}",
        platform.host(_, WasmAgent(host, code(module)))
      )
    })
  }

  test("JADE へ移っていく途中で落ちても、1 つだけが続ける") {
    between((_, _, crashes) => {
      crashes.run(starting = true)(
        name => Seq(away.agent(name), home.agent(name)),
        _ => s"go ${home.agent("wasm-dock")}"
      )
    })
  }

  Lead.values.foreach(lead => {
    def within(starting: Boolean)(
        journey: (JadeDesk, Site) => String => String
    ): Unit =
      lead.use(module)(desk => {
        // 落ちない方のホスト
        withHost(desk, "-", module)(site => {
          Crashes(desk, desk.port, module, Seq(desk.platform)).run(starting)(
            name => Seq(local(desk, name)),
            journey(desk, site),
            name =>
              if (!starting) {
                desk.createAgentOn(
                  site.container,
                  name,
                  code(module).kind.toString
                )
              }
          )
        })
      })

    test(s"$lead のもとで、ほかのコンテナーから移ってくる途中で落ちても、1 つだけが続ける") {
      within(starting = false)((desk, _) =>
        dock => go(s"$dock@${desk.platform}")
      )
    }

    test(s"$lead のもとで、ほかのコンテナーへ移っていく途中で落ちても、1 つだけが続ける") {
      within(starting = true)((_, site) => _ => go(site.dock))
    }
  })
}
