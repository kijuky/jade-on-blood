package io.github.kijuky.jade.blood

import jade.core.messaging.TopicUtility
import jade.lang.acl.ACLMessage
import scala.util.Random
import scala.util.Using

/** レプリカエージェントの、メッセージのほかのイベントと、レプリカとの接続の鍵。 */
class TwinEventSuite extends DiarySuite {
  private def withTwins(
      environment: Map[String, String] = Map.empty
  )(body: (JadePlatform, Twins) => Unit): Unit =
    Using.resource(JadePlatform())(platform => {
      Using.resource(Twins(platform, platform.port, environment))(twins => {
        body(platform, twins)
      })
    })

  private def newKey(): String =
    Random.nextBytes(32).map(b => f"$b%02x").mkString

  test("頼んだ時刻になると通知し、やめた分は通知しない") {
    withTwins()((platform, _) => {
      platform.tell("blood", "later 1500 slow")
      platform.tell("blood", "later 500 quick")
      platform.tell("blood", "later 700 no")
      platform.tell("blood", "never no")
      assertEquals(platform.nextContent(), Some("1:quick"))
      assertEquals(platform.nextContent(), Some("2:slow"))
      assertEquals(platform.nextContent(seconds = 2), None)
    })
  }

  test("リーダーが落ちても、頼んだ時刻のことはレプリカが通知する") {
    withTwins()((platform, twins) => {
      assertAnswer(platform, "a", "1:a")
      platform.tell("blood", "later 3000 b")
      assertAnswer(platform, "c", "2:c")
      twins.leader.crash()
      assertEquals(platform.nextContent(), Some("3:b"))
      assertEquals(platform.nextContent(seconds = 3), None)
    })
  }

  test("自分に送ったものは、自分に届く") {
    withTwins()((platform, twins) => {
      platform.tell("blood", "self me")
      assertAnswer(platform, "list", "me")
      twins.leader.crash()
      assertAnswer(platform, "list", "me")
    })
  }

  test("トピックと DF の購読は、リーダーが落ちたあとも、BackEnd の作り直しのあとも続く") {
    withTwins(Map("JADE_TOPICS" -> "1"))((platform, twins) => {
      def publish(content: String): Unit = {
        val message = ACLMessage(ACLMessage.INFORM)
        message.addReceiver(TopicUtility.createTopic("news"))
        message.setContent(content)
        platform.tell(message)
      }
      assertAnswer(platform, "topic news", "subscribed")
      assertAnswer(platform, "register diary", "1:registered")
      assertEquals(
        platform.searchDf("diary").map(_.getName.getLocalName),
        Seq("blood")
      )
      assertAnswer(platform, "watch diary", "2:blood")
      twins.leader.crash()
      twins.standby.await("leading blood")
      publish("first")
      assertEquals(platform.nextContent(seconds = 80), Some("3:first"))

      Using.resource(twins.restartLeader())(successor => {
        successor.await("now a standby")
        twins.standby.crash()
        platform.killMember()
        // 作り直されると、DF からは今の内容がもう 1 度届く
        assertEquals(
          Seq
            .fill(3)(platform.next(seconds = 10))
            .flatten
            .find(_.getSender.getLocalName == "blood")
            .map(_.getContent),
          Some("4:blood")
        )
        publish("second")
        assertEquals(platform.nextContent(), Some("5:second"))
      })
    })
  }

  test("状態を丸ごと送らなくても、レプリカはイベントから追いつく") {
    withTwins(Map("JADE_TWIN_EVERY" -> "1000"))((platform, twins) => {
      assertAnswer(platform, "pad 1000000", "padded")
      (1 to 20).foreach(i => assertAnswer(platform, s"m$i", s"$i:m$i"))
      platform.tell("blood", "later 3000 late")
      platform.tell("blood", "self me")
      assertAnswer(platform, "twice x", "one:x")
      assertEquals(platform.nextContent(), Some("two:x"))
      twins.leader.crash()
      assertEquals(platform.nextContent(), Some("23:late"))
      assertAnswer(
        platform,
        "list",
        ((1 to 20).map(i => s"m$i") ++ Seq("me", "x", "late")).mkString(",")
      )
    })
  }

  test("鍵の合うレプリカとだけ話し、リーダーが落ちれば引き継ぐ") {
    withTwins(Map("JADE_TWIN_KEY" -> newKey()))((platform, twins) => {
      assertAnswer(platform, "a", "1:a")
      twins.standby.crash()
      // 別の鍵のレプリカは、コピーを受け取れない
      Using.resource(
        twins.startStandby(Map("JADE_TWIN_KEY" -> newKey()))
      )(stranger => {
        stranger.await("refused a connection without the key")
        platform.tell("blood", "b")
        assertEquals(platform.nextContent(seconds = 3), None)
        assert(!stranger.output.exists(_.contains("now a standby")))
      })
      Using.resource(twins.startStandby())(standby => {
        assertEquals(platform.nextContent(), Some("2:b"))
        twins.leader.crash()
        standby.await("leading blood")
        assertAnswer(platform, "list", "a,b")
      })
    })
  }

  test("鍵がないと通知して動き、鍵のある相手とは話さない") {
    withTwins()((platform, twins) => {
      assert(twins.leader.output.exists(_.contains("no key")))
      twins.standby.crash()
      Using.resource(
        twins.startStandby(Map("JADE_TWIN_KEY" -> newKey()))
      )(standby => {
        standby.await("refused a connection without the key")
        platform.tell("blood", "a")
        assertEquals(platform.nextContent(seconds = 2), None)
      })
    })
  }
}
