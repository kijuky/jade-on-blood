package io.github.kijuky.jade.blood

import munit.FunSuite

import scala.concurrent.duration.*
import scala.util.Using

/** 代表がいなくなっても、控えが続きをします。 */
class TwinSuite extends FunSuite {
  override val munitTimeout: Duration = 150.seconds

  private def withTwins(body: (JadePlatform, Relay, Twins) => Unit): Unit =
    Using.resource(JadePlatform())(platform => {
      Using.resource(Relay(platform.port))(relay => {
        Using.resource(Twins(platform, relay.port))(twins => {
          body(platform, relay, twins)
        })
      })
    })

  private def assertAnswer(
      platform: JadePlatform,
      content: String,
      answer: String
  ): Unit = {
    platform.tell("blood", content)
    assertEquals(platform.nextContent(seconds = 80), Some(answer))
  }

  private def assertQuiet(platform: JadePlatform): Unit =
    assertEquals(platform.nextContent(seconds = 2), None)

  test("代表が落ちると、控えが続きの状態で引き継ぐ") {
    withTwins((platform, _, twins) => {
      assertAnswer(platform, "a", "1:a")
      assertAnswer(platform, "b", "2:b")
      twins.leader.crash()
      assertAnswer(platform, "c", "3:c")
      assertAnswer(platform, "list", "a,b,c")
      assertQuiet(platform)
    })
  }

  test("代表が落ちた時点で届いていたメッセージも、なくならず、順番も変わらない") {
    withTwins((platform, _, twins) => {
      // 控えが答えないので、代表は 1 通目を片づけられず、残りは JADE にたまる
      twins.toStandby.block()
      val sent = (1 to 5).map(i => s"m$i")
      sent.foreach(platform.tell("blood", _))
      twins.leader.crash()
      sent.zipWithIndex.foreach((content, i) => {
        assertEquals(platform.nextContent(), Some(s"${i + 1}:$content"))
      })
      assertAnswer(platform, "list", sent.mkString(","))
    })
  }

  test("控えに預けたあと、JADE に受け取ったと返す前に落ちても、1 回だけ片づける") {
    withTwins((platform, relay, twins) => {
      relay.block()
      relay.loseNextResponse(Side.Inp)
      assertAnswer(platform, "a", "1:a")
      twins.leader.crash()
      twins.standby.await("duplicated command")
      assertAnswer(platform, "list", "a")
      assertQuiet(platform)
    })
  }

  test("控えに預けたあと、送る前に落ちても、控えが送る") {
    withTwins((platform, relay, twins) => {
      relay.block()
      relay.cut(Side.Out)
      platform.tell("blood", "a")
      assertQuiet(platform)
      twins.leader.crash()
      assertEquals(platform.nextContent(), Some("1:a"))
      assertAnswer(platform, "list", "a")
    })
  }

  test("送ったものが届いたか分からないまま落ちても、相手には 1 回だけ届く") {
    withTwins((platform, relay, twins) => {
      relay.block()
      relay.loseNextResponse(Side.Out)
      assertAnswer(platform, "a", "1:a")
      twins.leader.crash()
      twins.standby.await("leading blood")
      assertQuiet(platform)
      assertAnswer(platform, "list", "a")
    })
  }

  test("届いたか分からないまま落ち、BackEnd までなくなると、同じ返事が 2 回届く") {
    withTwins((platform, relay, twins) => {
      relay.block()
      relay.loseNextResponse(Side.Out)
      assertAnswer(platform, "a", "1:a")
      twins.leader.crash()
      platform.killBackEnd()
      // どこまで受け取ったかを覚えていた BackEnd がいないので、控えの送り直しを見分けられない
      assertEquals(
        Seq.fill(2)(platform.next()).flatten.map(_.getSender.getLocalName),
        Seq("ams", "blood")
      )
      assertAnswer(platform, "list", "a")
    })
  }

  test("1 通から 2 つ送る途中で落ちても、1 回ずつ届く") {
    withTwins((platform, relay, twins) => {
      relay.block()
      relay.loseNextResponse(Side.Out)
      assertAnswer(platform, "twice a", "one:a")
      twins.leader.crash()
      assertEquals(platform.nextContent(), Some("two:a"))
      assertQuiet(platform)
    })
  }

  test("止まっていた代表が戻っても、更新は捨てられ、控えになって次に引き継ぐ") {
    withTwins((platform, _, twins) => {
      assertAnswer(platform, "a", "1:a")
      twins.leader.freeze()
      // JADE は、止まった相手に配ろうとして、60 秒待つ
      assertAnswer(platform, "b", "2:b")
      twins.leader.thaw()
      twins.leader.await("stepping down")
      twins.leader.await("now a standby")
      assertAnswer(platform, "c", "3:c")
      twins.standby.crash()
      assertAnswer(platform, "list", "a,b,c")
      assertQuiet(platform)
    })
  }

  test("代表と控えの間だけが切れても、続きをするのは片方だけ") {
    withTwins((platform, _, twins) => {
      assertAnswer(platform, "a", "1:a")
      twins.toStandby.block()
      platform.tell("blood", "b")
      twins.leader.await("waiting for the standby")
      twins.standby.await("leading blood, epoch 2")
      assertEquals(platform.nextContent(), Some("2:b"))
      twins.toStandby.unblock()
      twins.leader.await("stepping down")
      twins.leader.await("now a standby")
      assertAnswer(platform, "list", "a,b")
      assertQuiet(platform)
    })
  }

  test("控えが落ちると、代表は次の 1 通を片づけずに待ち、控えが戻ると続ける") {
    withTwins((platform, _, twins) => {
      twins.standby.crash()
      platform.tell("blood", "a")
      assertQuiet(platform)
      Using.resource(twins.startStandby())(_ => {
        assertEquals(platform.nextContent(), Some("1:a"))
        assertAnswer(platform, "list", "a")
      })
    })
  }

  test("頼まれて終わると、控えも一緒に終わる") {
    withTwins((platform, _, twins) => {
      assertAnswer(platform, "a", "1:a")
      assertAnswer(platform, "stop", "bye")
      Seq(twins.leader, twins.standby).foreach(program => {
        program.await("the end: a")
        assertEquals(program.exitCode(), Some(0))
      })
    })
  }
}
