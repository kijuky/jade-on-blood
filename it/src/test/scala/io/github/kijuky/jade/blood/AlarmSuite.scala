package io.github.kijuky.jade.blood

import munit.FunSuite

import java.nio.file.Path
import scala.annotation.tailrec

/** Blood で書いた、時間が来たら動く WASM のエージェントです。 */
class AlarmSuite extends FunSuite, WasmHosts {
  private val alarm =
    Path.of(System.getProperty("blood.build"), "alarm.wasm")

  /** `wanted` が届くまでに、数を何回通知したかです。 */
  @tailrec
  private def beatsUntil(desk: JadeDesk, wanted: String, beats: Int = 0): Int =
    desk.nextContent() match {
      case Some(`wanted`)                   => beats
      case Some(x) if x.startsWith("beat ") =>
        beatsUntil(desk, wanted, beats + 1)
      case other => fail(s"$wanted の前に $other が届きました")
    }

  test("決まった間隔で通知し、移っても、移れなくても続ける") {
    withHosts(Lead.Jade, alarm)((desk, _, second) => {
      desk.tell("counter", "every 300")
      assertEquals(beatsUntil(desk, "beat 3"), 2)
      desk.tell("counter", go(s"nobody@${desk.platform}"))
      beatsUntil(desk, "stayed (unreachable)")
      assert(desk.nextContent().exists(_.startsWith("beat ")))
      desk.tell("counter", go(second.dock))
      beatsUntil(desk, "arrived")
      assert(desk.nextContent().exists(_.startsWith("beat ")))
      assertEquals(desk.whereIs("counter"), Some(second.container))
      desk.tell("counter", "every 0")
      Thread.sleep(500)
      while (desk.nextContent(seconds = 1).nonEmpty) {}
      assertEquals(desk.nextContent(seconds = 1), None)
    })
  }
}
