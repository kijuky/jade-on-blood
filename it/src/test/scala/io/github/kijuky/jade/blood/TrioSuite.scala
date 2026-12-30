package io.github.kijuky.jade.blood

import scala.concurrent.duration.*
import scala.util.Random
import scala.util.Using

/** レプリカが 2 つあれば、どれか 1 つがいなくなっても、待たずに続けます。 */
class TrioSuite extends DiarySuite {
  // 数を増やして長く試すときは、環境変数 TRIO_CRASHES で変える
  private val crashes = sys.env.get("TRIO_CRASHES").fold(6)(_.toInt)
  override val munitTimeout: Duration = 150.seconds + crashes * 10.seconds

  private def withTrio(body: (JadePlatform, Trio) => Unit): Unit =
    Using.resource(JadePlatform())(platform => {
      Using.resource(Trio(platform))(trio => body(platform, trio))
    })

  test("レプリカが 1 つ落ちても、待たずに続ける") {
    withTrio((platform, trio) => {
      assertAnswer(platform, "a", "1:a")
      trio.crash(1)
      platform.tell("blood", "b")
      assertEquals(platform.nextContent(seconds = 2), Some("2:b"))
    })
  }

  test("リーダーが落ちると、残りの 2 つで選び、待たずに続ける") {
    withTrio((platform, trio) => {
      assertAnswer(platform, "a", "1:a")
      trio.crash(0)
      assertAnswer(platform, "b", "2:b")
      assertAnswer(platform, "list", "a,b")
    })
  }

  test("2 つ落ちると待ち、1 つ戻ると続ける") {
    withTrio((platform, trio) => {
      assertAnswer(platform, "a", "1:a")
      Seq(1, 2).foreach(trio.crash)
      platform.tell("blood", "b")
      assertEquals(platform.nextContent(seconds = 3), None)
      trio.begin(1)
      // 戻ったレプリカは、だれを選んだかを忘れている。残りの 1 つとも話せるまで、数に入れない
      assertEquals(platform.nextContent(seconds = 3), None)
      trio.begin(2)
      assertEquals(platform.nextContent(), Some("2:b"))
      assertAnswer(platform, "list", "a,b")
    })
  }

  test("止まっていたリーダーが戻っても、更新は捨てられ、レプリカになる") {
    withTrio((platform, trio) => {
      assertAnswer(platform, "a", "1:a")
      trio(0).freeze()
      assertAnswer(platform, "b", "2:b")
      trio(0).thaw()
      trio(0).await("now a standby")
      trio.crash(trio.leader(epoch = 2))
      assertAnswer(platform, "list", "a,b")
    })
  }

  test("頼まれて終わると、みんな一緒に終わる") {
    withTrio((platform, trio) => {
      assertAnswer(platform, "a", "1:a")
      assertAnswer(platform, "stop", "bye")
      (0 to 2).foreach(i => {
        trio(i).await("the end: a")
        assertEquals(trio(i).exitCode(), Some(0))
      })
    })
  }

  test(s"どれかを $crashes 回落としても、なくならず、順番も変わらない") {
    val seed = Random.nextLong()
    println(s"seed = $seed")
    val random = Random(seed)
    withTrio((platform, trio) => {
      val answers =
        (1 to crashes).flatMap(i => {
          val words = (1 to 5).map(j => s"m$i-$j")
          words.foreach(platform.tell("blood", _))
          val at = random.nextInt(3)
          trio.crash(at)
          trio.restart(at)
          // 引き継いだリーダーがつなぐのと同時に送ると、JADE が固まることがある（kijuky/jade#17）ので、返事を待って次へ進む
          val answers = readUntil(platform, words.last)
          assertEquals(answers.distinct.filter(words.contains), words)
          answers
        })
      // JADE が別の番号で配り直したものは、続けて 2 回片づくことがある
      println(s"$crashes crashes, ${answers.size - 5 * crashes} repeated")
      assert(answers.size - 5 * crashes <= crashes)
      assertAnswer(platform, "list", answers.mkString(","))
    })
  }

  /** 日記に書き足した語を、`last` の返事が来るまで集めます。 */
  private def readUntil(platform: JadePlatform, last: String): Seq[String] =
    platform.nextContent(seconds = 80) match {
      case Some(s"${_}:$word") if word == last => Seq(word)
      case Some(s"${_}:$word") => word +: readUntil(platform, last)
      case other               => fail(s"返事がありません: $other")
    }
}
