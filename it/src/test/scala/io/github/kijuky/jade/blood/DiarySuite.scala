package io.github.kijuky.jade.blood

import munit.FunSuite

import scala.concurrent.duration.*

/** レプリカのある日記のエージェント `blood` を相手にするテスト。 */
trait DiarySuite extends FunSuite {
  override val munitTimeout: Duration = 150.seconds

  /** 引き継ぎの間は返事が遅れるので、長めに待ちます。 */
  def assertAnswer(
      platform: JadePlatform,
      content: String,
      answer: String
  ): Unit = {
    platform.tell("blood", content)
    assertEquals(platform.nextContent(seconds = 80), Some(answer))
  }
}
