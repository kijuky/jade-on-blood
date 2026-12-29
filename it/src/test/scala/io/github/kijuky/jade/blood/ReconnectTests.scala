package io.github.kijuky.jade.blood

import munit.FunSuite

/** 平文と TLS のどちらにも当てはまる、つなぎ直しのテスト。 */
trait ReconnectTests { this: FunSuite =>

  /** エージェントが返事の頭に付ける語です。 */
  protected def prefix: String

  /** 中継を通してつないだ `blood` と話せるようになってから、`body` を動かします。 */
  protected def withAgent(body: (JadePlatform, Proxy) => Unit): Unit

  /** `content` を送り、返事が 1 回だけ届くことを確かめます。 */
  protected def assertOnce(platform: JadePlatform, content: String): Unit = {
    platform.tell("blood", content)
    assertAnsweredOnce(platform, content)
  }

  protected def assertAnsweredOnce(
      platform: JadePlatform,
      content: String
  ): Unit = {
    assertEquals(platform.nextContent(), Some(s"$prefix:$content"))
    assertEquals(platform.nextContent(seconds = 2), None)
  }

  Seq(Seq(Side.Out), Seq(Side.Inp), Side.values.toSeq).foreach(sides => {
    test(s"${sides.mkString("と")}が切れても、つなぎ直して 1 回だけ届く") {
      withAgent((platform, relay) => {
        relay.cut(sides*)
        assertOnce(platform, "after")
      })
    }
  })
}
