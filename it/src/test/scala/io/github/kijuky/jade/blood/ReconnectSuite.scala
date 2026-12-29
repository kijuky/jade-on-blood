package io.github.kijuky.jade.blood

import jade.imtp.leap.JICP.JICPProtocol
import munit.FunSuite

import scala.util.Using

/** 接続が切れても、メッセージはなくならず、重なりもしません。 */
class ReconnectSuite extends FunSuite with ReconnectTests {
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

  override protected def prefix: String = "heard"

  override protected def withAgent(
      body: (JadePlatform, Proxy) => Unit
  ): Unit =
    withEcho()((platform, relay, _) => {
      body(platform, relay)
    })

  test("送ったあとに返事だけがなくなっても、相手には 1 回だけ届く") {
    withEcho()((platform, relay, _) => {
      relay.loseNextResponse(Side.Out)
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
      assertOnce(platform, "still here")
    })
  }

  test("圧縮の印のあるコマンドを断っても、接続は続き、つなぎ直せば届く") {
    withEcho()((platform, relay, blood) => {
      relay.markNextCommand(Side.Inp)
      platform.tell("blood", "marked")
      blood.await("compressed packets are not supported")
      relay.cut(Side.Inp)
      assertAnsweredOnce(platform, "marked")
    })
  }

  test("JADE は、圧縮の印があっても、圧縮されていないものとして読む") {
    withEcho()((platform, relay, _) => {
      relay.markNextCommand(Side.Out)
      assertOnce(platform, "plain")
    })
  }
}
