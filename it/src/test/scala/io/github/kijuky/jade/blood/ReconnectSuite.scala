package io.github.kijuky.jade.blood

import io.github.kijuky.jade.blood.Relay.Side
import jade.imtp.leap.JICP.JICPProtocol
import munit.FunSuite

import scala.util.Using

/** 接続が切れても、メッセージはなくならず、重なりもしません。 */
class ReconnectSuite extends FunSuite {
  private def withEcho(environment: (String, String)*)(
      body: (JadePlatform, Relay, Program) => Unit
  ): Unit =
    Using.resource(JadePlatform())(platform => {
      Using.resource(Relay(platform.port))(relay => {
        Using.resource(Program.probe(relay.port, "blood", environment.toMap))(
          echo => {
            // INP がつながってから始める
            platform.tell("blood", "ready")
            assertEquals(platform.nextContent(), Some("heard:ready"))
            body(platform, relay, echo)
          }
        )
      })
    })

  private def assertOnce(platform: JadePlatform, content: String): Unit = {
    assertEquals(platform.nextContent(), Some(s"heard:$content"))
    assertEquals(platform.nextContent(seconds = 2), None)
  }

  Seq(Seq(Side.Out), Seq(Side.Inp), Seq(Side.Out, Side.Inp)).foreach(sides => {
    test(s"${sides.mkString("と")}が切れても、つなぎ直して届く") {
      withEcho()((platform, relay, _) => {
        relay.cut(sides*)
        platform.tell("blood", "after")
        assertOnce(platform, "after")
      })
    }
  })

  test("送ったあとに返事だけがなくなっても、相手には 1 回だけ届く") {
    withEcho()((platform, relay, _) => {
      relay.loseNextResponse(Side.Out)
      platform.tell("blood", "once")
      assertOnce(platform, "once")
      // 同じ番号でもう 1 度送っている
      val sent =
        relay.passed.collect({
          case Relay.Passed(Side.Out, JICPProtocol.COMMAND_TYPE, session) =>
            session
        })
      assert(sent.zip(sent.drop(1)).exists({ case (a, b) => a == b }), sent)
    })
  }

  test("受けたあとに返事だけがなくなっても、エージェントは 1 回だけ受け取る") {
    withEcho()((platform, relay, echo) => {
      relay.loseNextResponse(Side.Inp)
      platform.tell("blood", "once")
      assertOnce(platform, "once")
      echo.await("duplicated command")
    })
  }

  test("送るものがなくても、生きていることを知らせ続ける") {
    withEcho("JADE_KEEP_ALIVE_MS" -> "300")((platform, relay, _) => {
      Thread.sleep(2000)
      val alive =
        relay.passed.count(packet =>
          packet.side == Side.Out && packet.kind == JICPProtocol.KEEP_ALIVE_TYPE
        )
      assert(alive >= 3, s"$alive 回")
      platform.tell("blood", "still here")
      assertOnce(platform, "still here")
    })
  }

  test("圧縮の印のあるコマンドを断っても、接続は続き、つなぎ直せば届く") {
    withEcho()((platform, relay, blood) => {
      relay.markNextCommand(Side.Inp)
      platform.tell("blood", "marked")
      blood.await("compressed packets are not supported")
      relay.cut(Side.Inp)
      assertOnce(platform, "marked")
    })
  }

  test("JADE は、圧縮の印があっても、圧縮されていないものとして読む") {
    withEcho()((platform, relay, _) => {
      relay.markNextCommand(Side.Out)
      platform.tell("blood", "plain")
      assertOnce(platform, "plain")
    })
  }
}
