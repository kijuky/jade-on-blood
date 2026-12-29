package io.github.kijuky.jade.blood

import jade.domain.FIPAAgentManagement.AMSAgentDescription
import jade.lang.acl.ACLMessage
import munit.FunSuite

import scala.util.Using

/** 本物の JADE の AMS から、Blood で書いたエージェントを管理します。 */
class ManagementSuite extends FunSuite {
  private def suspend(platform: JadePlatform): Unit = {
    platform.setState("blood", AMSAgentDescription.SUSPENDED)
    assertEquals(
      platform.next().map(_.getPerformative),
      Some(ACLMessage.INFORM)
    )
  }

  test("止めている間はメッセージが溜まり、再開すると順番に届く") {
    Using.resource(JadePlatform())(platform => {
      Using.resource(Program.probe(platform.port, "blood"))(_ => {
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
    Using.resource(JadePlatform())(platform => {
      Using.resource(Program.probe(platform.port, "blood"))(_ => {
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

  test("知らない種類のエージェントは断る") {
    Using.resource(JadePlatform())(platform => {
      Using.resource(Program.probe(platform.port, "blood"))(_ => {
        platform.createAgent("newborn", "unknown")
        val answer = platform.next().getOrElse(fail("返事がありません"))
        assertEquals(answer.getPerformative, ACLMessage.FAILURE)
        assert(answer.getContent.contains("unknown"), answer.getContent)
      })
    })
  }

  test("止まったままのエージェントも消せる") {
    Using.resource(JadePlatform())(platform => {
      Using.resource(Program.probe(platform.port, "blood"))(echo => {
        suspend(platform)
        platform.killAgent("blood")
        assertEquals(echo.exitCode(), Some(1))
      })
    })
  }
}
