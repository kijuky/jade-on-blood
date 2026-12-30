package io.github.kijuky.jade.blood

import jade.lang.acl.ACLMessage
import munit.FunSuite

import scala.util.Using

/** Blood で書いたメインコンテナーの AMS に、オリジナルの JADE のクラスで作った頼みごとをします。 */
class AmsSuite extends FunSuite {
  private val second = "Container-2"

  /** JADE の通常のコンテナーを、もう 1 つ、別の JVM で参加させます。 */
  private def withPeer(body: (BloodPlatform, Program) => Unit): Unit =
    Using.resource(BloodPlatform())(platform => {
      Using.resource(Program.peer(platform.port, "nobody", "x"))(peer => {
        platform.lead.await(s"container $second joined")
        peer.await("asker is ready")
        body(platform, peer)
      })
    })

  private def expect(platform: BloodPlatform, performative: Int): String = {
    val answer = platform.next().getOrElse(fail("返事がありません"))
    assertEquals(answer.getPerformative, performative, answer.getContent)
    answer.getContent
  }

  test("コンテナーと、そこに居るエージェントと、ロケーションを答える") {
    withPeer((platform, _) => {
      assertEquals(
        platform.containers(),
        Seq("Main-Container", platform.name, second)
      )
      val main = platform.agentsOn("Main-Container")
      assert(Set("ams", "lead").subsetOf(main), main)
      assertEquals(platform.agentsOn(platform.name), Set("tester"))
      assertEquals(platform.whereIs("lead"), Some("Main-Container"))
      assertEquals(platform.whereIs("asker"), Some(second))
    })
  }

  test("JADE のコンテナーに JADE のエージェントを作り、消す") {
    withPeer((platform, _) => {
      def create(name: String) =
        platform.createAgentOn(
          second,
          name,
          classOf[Asker].getName,
          "tester",
          "hello"
        )
      create("new-%C")
      expect(platform, ACLMessage.INFORM)
      assertEquals(platform.nextContent(), Some("hello"))
      platform.killAgent(s"new-$second")
      val answers = Iterator.continually(platform.next()).flatten
      val done = answers.find(_.getSender.getLocalName == "ams")
      assertEquals(done.map(_.getPerformative), Some(ACLMessage.INFORM))
      assertEquals(platform.stateOf(s"new-$second"), None)

      create("lead")
      assert(
        expect(platform, ACLMessage.FAILURE).contains("already-registered")
      )
      platform.killAgent("ams")
      assert(expect(platform, ACLMessage.FAILURE).contains("unauthorised"))
      platform.killAgent("nobody")
      expect(platform, ACLMessage.FAILURE)
    })
  }

  test("JADE のコンテナーどうしで、状態を持ったまま、エージェントを移したり、クローンを作ったりする") {
    withPeer((platform, _) => {
      def where(name: String) = {
        platform.tell(name, "where?")
        platform.nextContent()
      }
      platform.host("traveller", Traveller())
      assertEquals(where("traveller"), Some(s"1 on ${platform.name}"))

      platform.moveAgent("traveller", second)
      expect(platform, ACLMessage.INFORM)
      assertEquals(platform.whereIs("traveller"), Some(second))
      assertEquals(where("traveller"), Some(s"2 on $second"))

      platform.cloneAgent("traveller", platform.name, "twin")
      expect(platform, ACLMessage.INFORM)
      assertEquals(where("twin"), Some(s"3 on ${platform.name}"))
      assertEquals(where("traveller"), Some(s"3 on $second"))

      // Blood のコンテナーは、Java のクラスを受け取れない
      platform.moveAgent("traveller", "Main-Container")
      expect(platform, ACLMessage.FAILURE)
      assertEquals(where("traveller"), Some(s"4 on $second"))
    })
  }

  test("よそのプラットフォームのエージェントを、レジストリに載せて消す") {
    Using.resource(BloodPlatform())(platform => {
      platform.list("far@away", on = true)
      expect(platform, ACLMessage.INFORM)
      platform.list("far@away", on = true)
      assert(
        expect(platform, ACLMessage.FAILURE).contains("already-registered")
      )
      platform.list("far@away", on = false)
      expect(platform, ACLMessage.INFORM)
      platform.list("far@away", on = false)
      assert(expect(platform, ACLMessage.FAILURE).contains("not-registered"))
    })
  }

  test("コンテナーを終わらせ、プラットフォームごと終わらせる") {
    withPeer((platform, peer) => {
      platform.killContainer(second)
      expect(platform, ACLMessage.INFORM)
      assertEquals(peer.exitCode(), Some(0))
      assertEquals(
        platform.containers(),
        Seq("Main-Container", platform.name)
      )
      platform.shutdown()
      platform.lead.await(s"container ${platform.name} left")
      // 動いていたエージェントは、途中で終わる
      assertEquals(platform.lead.exitCode(), Some(1))
    })
  }
}
