package io.github.kijuky.jade.blood

import jade.imtp.leap.JICP.JICPProtocol
import jade.lang.acl.ACLMessage
import munit.FunSuite

import scala.util.Using

/** 何も流れない間は接続を切り、メッセージをなくさずに再開します。相手は `BEManagementService` の BackEnd です。 */
class DropDownSuite extends FunSuite {
  private def withResting(more: (String, String)*)(
      body: (JadePlatform, Relay, Program) => Unit
  ): Unit =
    Using.resource(JadePlatform())(platform => {
      Using.resource(Relay(platform.restfulPort))(relay => {
        val environment = Map("JADE_DROP_DOWN_MS" -> "500") ++ more
        Using.resource(Program.probe(relay.port, "blood", environment))(
          blood => {
            body(platform, relay, blood)
          }
        )
      })
    })

  test("何も流れなければ休み、送るときに再接続して、たまったメッセージも受け取る") {
    withResting()((platform, relay, blood) => {
      platform.tell("blood", "wait 2500")
      blood.await("connection dropped")
      assert(relay.passed.exists(_.kind == JICPProtocol.DROP_DOWN_TYPE))
      platform.tell("blood", "hello")
      assertEquals(platform.nextContent(seconds = 1), None)

      assertEquals(platform.nextContent(), Some("done"))
      assertEquals(platform.nextContent(), Some("heard:hello"))
      assertEquals(platform.nextContent(seconds = 2), None)
    })
  }

  test("送るものがなくても、起こせばたまったメッセージを受け取る") {
    withResting()((platform, _, blood) => {
      platform.tell("blood", "nap 2000")
      blood.await("connection dropped")
      platform.tell("blood", "hello")
      assertEquals(platform.nextContent(), Some("heard:hello"))
      // また休める
      blood.await("connection dropped")
    })
  }

  test("起きたあとに何も流れなくても、また休む") {
    withResting()((platform, _, blood) => {
      platform.tell("blood", "nap 1000")
      blood.await("connection dropped")
      blood.await("INP connected")
      blood.await("connection dropped", 5)
    })
  }

  test("再接続した返事より先にコマンドが届いても、応えて、たまったメッセージを受け取る") {
    withResting()((platform, relay, blood) => {
      platform.tell("blood", "nap 1500")
      blood.await("connection dropped")
      platform.tell("blood", "hello")
      relay.holdNextJoin()
      assertEquals(platform.nextContent(seconds = 5), Some("heard:hello"))
      platform.tell("blood", "again")
      assertEquals(platform.nextContent(seconds = 5), Some("heard:again"))
    })
  }

  test("メッセージが流れている間は休まない") {
    withResting()((platform, relay, _) => {
      (1 to 10).foreach(i => {
        platform.tell("blood", s"$i")
        assertEquals(platform.nextContent(), Some(s"heard:$i"))
        Thread.sleep(200)
      })
      val drops =
        relay.passed.count(packet =>
          packet.side == Side.Out &&
            packet.kind == JICPProtocol.DROP_DOWN_TYPE
        )
      assertEquals(drops, 0)
    })
  }

  test("休む間に BackEnd がなくなっても、起きたら作り直して登録し直す") {
    // 届けられないメッセージがあると、BackEnd はこの時間であきらめて終わる
    withResting("JADE_MAX_DISCONNECTION_MS" -> "300")((platform, _, blood) => {
      platform.tell("blood", "nap 2500")
      blood.await("connection dropped")
      // JADE が接続を閉じている途中に送ると、BackEnd はあきらめず、起きたときに届ける
      Thread.sleep(300)
      platform.tell("blood", "lost")
      assertEquals(
        platform.next().map(_.getPerformative),
        Some(ACLMessage.FAILURE)
      )
      blood.await("BackEnd is gone")
      blood.await("registering blood again")
      Iterator.continually(platform.stateOf("blood")).find(_.nonEmpty)
      platform.tell("blood", "hello")
      assertEquals(platform.nextContent(), Some("heard:hello"))
      blood.await("connection dropped")
    })
  }
}
