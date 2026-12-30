package io.github.kijuky.jade.blood

import jade.domain.FIPAAgentManagement.AMSAgentDescription.ACTIVE
import jade.domain.FIPAAgentManagement.AMSAgentDescription.SUSPENDED
import jade.lang.acl.ACLMessage

import scala.util.Using

/** レプリカエージェントを、オリジナルの JADE の AMS から作成し、一時停止し、再開します。 */
class TwinOrderSuite extends TwinOrderTests(JadePlatform())

/** 同じことを、Blood のメインコンテナーの AMS から確かめます。 */
class MainTwinOrderSuite extends TwinOrderTests(BloodPlatform(Joining.Split))

abstract class TwinOrderTests(start: => JadeDesk) extends DiarySuite {
  private val kind = "probe.Diary[version=2]"

  private def withTwins(created: Boolean)(
      body: (JadeDesk, Twins) => Unit
  ): Unit =
    Using.resource(start)(platform => {
      Using.resource(Twins(platform, platform.port, created = created))(
        body(platform, _)
      )
    })

  private def expect(platform: JadeDesk, performative: Int): Unit =
    assertEquals(
      platform.next().map(_.getPerformative),
      Some(performative)
    )

  private def setState(platform: JadeDesk, state: String): Unit = {
    platform.setState("blood", state)
    expect(platform, ACLMessage.INFORM)
    assertEquals(platform.stateOf("blood"), Some(state))
  }

  private def assertQuiet(platform: JadeDesk): Unit =
    assertEquals(platform.nextContent(seconds = 2), None)

  test("一時停止の間に届いたものは、リーダーが落ちても残り、再開すると順に片づける") {
    withTwins(created = false)((platform, twins) => {
      assertAnswer(platform, "a", "1:a")
      platform.tell("blood", "later 300 alarm")
      setState(platform, SUSPENDED)
      platform.tell("blood", "b")
      platform.tell("blood", "c")
      assertQuiet(platform)
      twins.leader.crash()
      twins.standby.await("leading blood")
      platform.tell("blood", "d")
      assertQuiet(platform)
      assertEquals(platform.stateOf("blood"), Some(SUSPENDED))
      platform.setState("blood", ACTIVE)
      // AMS の返事と、たまっていたものへの返事は、どちらが先に届くか決まっていない
      val heard = Seq.fill(5)(platform.nextContent()).flatten
      assertEquals(
        heard.filterNot(_.startsWith("(")),
        Seq("2:b", "3:c", "4:d", "5:alarm")
      )
    })
  }

  test("AMS から作成されるまで待ち、作成したリーダーが落ちても続ける") {
    withTwins(created = true)((platform, twins) => {
      platform.createAgent("blood", "probe.Diary[version=1]")
      expect(platform, ACLMessage.FAILURE)
      // 名前がもう使われている
      platform.createAgent("tester", kind)
      expect(platform, ACLMessage.FAILURE)
      platform.createAgent("blood", kind, "x", "y")
      expect(platform, ACLMessage.INFORM)
      assertAnswer(platform, "a", "3:a")
      platform.createAgent("another", kind)
      expect(platform, ACLMessage.FAILURE)
      twins.leader.crash()
      assertAnswer(platform, "list", "x,y,a")
    })
  }

  test("作成を待つ間にリーダーが落ちても、代わったレプリカが作成に応える") {
    withTwins(created = true)((platform, twins) => {
      twins.leader.crash()
      twins.standby.await("waiting to be created")
      // JADE は、前のリーダーの接続が切れたことに、次の依頼を送ろうとして気付く。その依頼は失敗し、少しあとの依頼から通る
      val answers =
        Iterator.continually({
          platform.createAgent("blood", kind)
          val answer = platform.next().map(_.getPerformative)
          if (!answer.contains(ACLMessage.INFORM)) Thread.sleep(1000)
          answer
        })
      assert(answers.take(3).contains(Some(ACLMessage.INFORM)))
      assertAnswer(platform, "a", "1:a")
    })
  }
}
