package io.github.kijuky.jade.blood

import jade.domain.FIPAAgentManagement.AMSAgentDescription
import jade.lang.acl.ACLMessage
import munit.FunSuite

import scala.util.Using

/** オリジナルの JADE の AMS から、Blood で書いたエージェントを管理します。 */
class ManagementSuite extends ManagementTests(JadePlatform(), Joining.Split)

/** 同じことを、通常のコンテナーで確かめます。 */
class FullManagementSuite
    extends ManagementTests(JadePlatform(joining = Joining.Full), Joining.Full)

/** 同じことを、Blood のメインコンテナーの AMS から確かめます。 */
class MainManagementSuite extends ManagementTests(BloodPlatform(), Joining.Full)

/** 同じことを、Blood のメインコンテナーにつないだ分割コンテナーで確かめます。 */
class MainSplitManagementSuite
    extends ManagementTests(BloodPlatform(Joining.Split), Joining.Split)

abstract class ManagementTests(start: => JadeDesk, joining: Joining)
    extends FunSuite {
  private def suspend(platform: JadeDesk): Unit = {
    platform.setState("blood", AMSAgentDescription.SUSPENDED)
    assertEquals(
      platform.next().map(_.getPerformative),
      Some(ACLMessage.INFORM)
    )
  }

  test("止めている間はメッセージが溜まり、再開すると順番に届く") {
    Using.resource(start)(platform => {
      Using.resource(joining.probe(platform.port, "blood"))(_ => {
        suspend(platform)
        assertEquals(
          platform.stateOf("blood"),
          Some(AMSAgentDescription.SUSPENDED)
        )
        Seq("a", "b").foreach(platform.tell("blood", _))
        assertEquals(platform.nextContent(seconds = 2), None)

        platform.setState("blood", AMSAgentDescription.ACTIVE)
        // AMS の返事も、どこかに混ざる
        val answers = Seq.fill(3)(platform.nextContent()).flatten
        assertEquals(
          answers.filter(_.startsWith("heard:")),
          Seq("heard:a", "heard:b")
        )
        assertEquals(
          platform.stateOf("blood"),
          Some(AMSAgentDescription.ACTIVE)
        )
      })
    })
  }

  test("AMS から頼まれたエージェントを作り、返事のあとはすぐに話せる") {
    Using.resource(start)(platform => {
      Using.resource(joining.probe(platform.port, "blood"))(_ => {
        platform.createAgent("newborn", "greeter", "a", "b")
        assertEquals(
          platform.next().map(_.getPerformative),
          Some(ACLMessage.INFORM)
        )
        platform.tell("newborn", "hi")
        assertEquals(platform.nextContent(), Some("hello a,b"))
      })
    })
  }

  test("種類の名前に付けた条件が合えば作り、合わなければ理由を付けて拒否する") {
    Using.resource(start)(platform => {
      Using.resource(joining.probe(platform.port, "blood"))(_ => {
        def create(kind: String) = {
          platform.createAgent("newborn", kind)
          val answer = platform.next().getOrElse(fail("返事がありません"))
          (answer.getPerformative, answer.getContent)
        }

        Seq(
          "unknown" -> "class unknown not found",
          "example.Echo[runtime=wasm,version=1.2]" -> "not available with runtime=wasm",
          "example.Echo[version=2]" -> "not available with version=2"
        ).foreach((kind, reason) => {
          val (performative, content) = create(kind)
          assertEquals(performative, ACLMessage.FAILURE)
          assert(content.contains(reason), content)
        })

        val (performative, content) =
          create("example.Echo[runtime=blood,version=1.2]")
        assertEquals(performative, ACLMessage.INFORM, content)
        platform.tell("newborn", "hi")
        assertEquals(platform.nextContent(), Some("hello "))
      })
    })
  }

  test("止まったままのエージェントも消せる") {
    Using.resource(start)(platform => {
      Using.resource(joining.probe(platform.port, "blood"))(echo => {
        suspend(platform)
        platform.killAgent("blood")
        assertEquals(echo.exitCode(), Some(1))
      })
    })
  }
}
