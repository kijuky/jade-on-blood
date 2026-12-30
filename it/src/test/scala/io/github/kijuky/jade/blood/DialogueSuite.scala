package io.github.kijuky.jade.blood

import io.github.kijuky.jade.dialogue.JadeDuetAgent
import jade.lang.acl.ACLMessage
import munit.FunSuite

import scala.concurrent.Await
import scala.concurrent.Promise
import scala.concurrent.duration.*
import scala.util.Using

/** FIPA のプロトコルの対話を、JADE の `jade.proto` で書いた相手とします。 */
class DialogueSuite extends FunSuite {
  private def withDuet(
      body: (JadePlatform, Program, Promise[String], Promise[String]) => Unit
  ): Unit =
    Using.resource(JadePlatform())(platform => {
      val (report, cancelled) = (Promise[String](), Promise[String]())
      platform.host("jade", JadeDuetAgent(report, cancelled))
      Using.resource(Program.probe(platform.port, "blood"))(blood => {
        body(platform, blood, report, cancelled)
      })
    })

  test("Blood から始めた 5 つの対話を、JADE と終える") {
    withDuet((platform, _, _, cancelled) => {
      platform.tell("blood", "duet jade")
      assertEquals(
        platform.nextContent().map(_.replace("Performative.", "")),
        Some(
          "Agree, Inform did it; Inform built for 10; AcceptProposal ok; first, last; Inform committed"
        )
      )
      assertEquals(Await.result(cancelled.future, 10.seconds), "news")
    })
  }

  test("JADE から始めた 5 つの対話に応じる") {
    withDuet((platform, blood, report, _) => {
      val go = ACLMessage(ACLMessage.INFORM)
      go.addReceiver(jade.core.AID("jade", jade.core.AID.ISLOCALNAME))
      go.setProtocol("go")
      go.setContent("blood")
      platform.tell(go)
      assertEquals(
        Await.result(report.future, 30.seconds),
        "did it; built for 10; ok; news; committed"
      )
      blood.await("news was cancelled")
    })
  }
}
