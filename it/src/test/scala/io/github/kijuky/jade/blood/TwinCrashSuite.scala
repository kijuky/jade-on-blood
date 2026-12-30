package io.github.kijuky.jade.blood

import munit.FunSuite

import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean
import scala.annotation.tailrec
import scala.concurrent.duration.*
import scala.util.Random
import scala.util.Using

/** リーダーを、でたらめな時に落とし続けます。 */
class TwinCrashSuite extends FunSuite {
  // 数を増やして長く試すときは、環境変数 TWIN_CRASHES で変える
  private val crashes = sys.env.get("TWIN_CRASHES").fold(5)(_.toInt)
  override val munitTimeout: Duration = 60.seconds + crashes * 10.seconds

  /** `JADE_TWIN` に渡すポートと、それで動いているプロセス。 */
  private type Twin = (String, Program)

  private def start(platform: JadePlatform, ports: String): Twin = (
    ports,
    Program.startProbe(platform.port, "blood", Map("JADE_TWIN" -> ports))
  )

  /** 落としたリーダーをレプリカとして動かし直しながら、リーダーを `left` 回落とします。最後に動いている 2 つを返します。 */
  @tailrec
  private def crash(platform: JadePlatform, random: Random, left: Int)(
      leader: Twin,
      standby: Twin
  ): Seq[Program] =
    if (left == 0) { Seq(leader(1), standby(1)) }
    else {
      Thread.sleep(random.between(0L, 400L))
      leader(1).crash()
      standby(1).await("leading blood")
      val next = start(platform, leader(0))
      next(1).await("now a standby")
      crash(platform, random, left - 1)(standby, next)
    }

  /** `sending` が `false` になるまで、番号を付けて送り続けます。最後に日記を尋ね、送った数を返します。 */
  private def send(platform: JadePlatform, sending: AtomicBoolean): Int = {
    val sent =
      Iterator
        .from(1)
        .takeWhile(_ => sending.get())
        .map(i => {
          platform.tell("blood", s"twice m$i")
          Thread.sleep(20)
        })
        .size
    platform.tell("blood", "list")
    sent
  }

  test(s"リーダーを $crashes 回落としても、メッセージはなくならず、届いた順に片づける") {
    val seed = Random.nextLong()
    println(s"seed = $seed")
    val (a, b) = (JadePlatform.freePort(), JadePlatform.freePort())
    Using.resource(JadePlatform())(platform => {
      val leader = start(platform, s"$a $b first")
      val standby = start(platform, s"$b $a")
      leader(1).await("the standby has seq")
      val sending = AtomicBoolean(true)
      val sent =
        CompletableFuture.supplyAsync(() => send(platform, sending))
      val last = crash(platform, Random(seed), crashes)(leader, standby)
      sending.set(false)
      val count = sent.join()

      val answers =
        Iterator
          .continually(platform.nextContent(seconds = 30))
          .takeWhile(_.exists(!_.startsWith("m1,")))
          .flatten
          .toList
      last.foreach(_.close())
      // 配り直しの途中で落ちると、JADE は同じメッセージを別の番号でもう 1 度配るので、見分けられない
      val pairs = answers.grouped(2).toList
      val distinct =
        pairs.zip(Nil +: pairs).collect({ case (a, b) if a != b => a })
      val repeated = pairs.size - distinct.size
      println(s"$crashes crashes, $count messages, $repeated repeated")
      assertEquals(
        distinct,
        (1 to count).toList.map(i => List(s"one:m$i", s"two:m$i"))
      )
      assert(repeated <= crashes)
    })
  }
}
