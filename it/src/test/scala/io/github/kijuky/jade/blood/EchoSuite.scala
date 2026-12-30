package io.github.kijuky.jade.blood

import jade.core.AID
import jade.lang.acl.ACLMessage
import munit.FunSuite

import scala.util.Using

/** Blood で書いたエージェントが、オリジナルの JADE のプラットフォームに参加します。 */
class EchoSuite extends EchoTests(Joining.Split)

/** 同じことを、通常のコンテナーで確かめます。 */
class FullEchoSuite extends EchoTests(Joining.Full)

abstract class EchoTests(joining: Joining) extends FunSuite {

  test("メッセージの内容と項目が、行きも帰りもそのまま届く") {
    Using.resource(JadePlatform())(platform => {
      Using.resource(joining.probe(platform.port, "blood"))(_ => {
        val request = ACLMessage(ACLMessage.REQUEST)
        request.addReceiver(AID("blood", AID.ISLOCALNAME))
        request.setContent("日本語と絵文字😀")
        request.setLanguage("fipa-sl")
        request.setOntology("greeting")
        request.setProtocol("fipa-request")
        request.setConversationId("c-1")
        request.setReplyWith("w-1")
        platform.tell(request)

        val reply = platform.next().getOrElse(fail("返事がありません"))
        assertEquals(reply.getPerformative, ACLMessage.INFORM)
        assertEquals(reply.getContent, "heard:日本語と絵文字😀")
        assertEquals(reply.getSender.getLocalName, "blood")
        assertEquals(reply.getLanguage, "fipa-sl")
        assertEquals(reply.getOntology, "greeting")
        assertEquals(reply.getProtocol, "fipa-request")
        assertEquals(reply.getConversationId, "c-1")
        assertEquals(reply.getInReplyTo, "w-1")
      })
    })
  }

  test("番号が一巡しても、順番どおりに届く") {
    Using.resource(JadePlatform())(platform => {
      Using.resource(joining.probe(platform.port, "blood"))(_ => {
        val contents = (1 to 50).map(n => s"m$n")
        contents.foreach(platform.tell("blood", _))
        assertEquals(
          contents.flatMap(_ => platform.nextContent()),
          contents.map(content => s"heard:$content")
        )
      })
    })
  }

  test("終わったエージェントは、プラットフォームからいなくなる") {
    Using.resource(JadePlatform())(platform => {
      Using.resource(joining.probe(platform.port, "blood"))(echo => {
        platform.tell("blood", "stop")
        assertEquals(echo.exitCode(), Some(0))
        platform.tell("blood", "anyone?")
        val answer = platform.next().getOrElse(fail("通知がありません"))
        assertEquals(answer.getPerformative, ACLMessage.FAILURE)
        assertEquals(answer.getSender.getLocalName, "ams")
      })
    })
  }

  test("使われている名前では、登録を拒否されて終わる") {
    Using.resource(JadePlatform())(platform => {
      Using.resource(joining.startProbe(platform.port, "tester"))(echo => {
        // BackEnd は、同じ名前のエージェントのことを、権限の誤りとして返す
        echo.await(joining match {
          case Joining.Split => "refused: jade.security.JADESecurityException"
          case Joining.Full  => "refused: jade.core.NameClashException"
        })
        assertEquals(echo.exitCode(), Some(1))
      })
    })
  }

  test("メインコンテナーからエージェントを消せる") {
    Using.resource(JadePlatform())(platform => {
      Using.resource(joining.probe(platform.port, "blood"))(echo => {
        platform.killAgent("blood")
        assertEquals(echo.exitCode(), Some(1))
      })
    })
  }

  test("メインコンテナーが終わると、こちらも終わる") {
    Using.resource(JadePlatform())(platform => {
      Using.resource(joining.probe(platform.port, "blood"))(echo => {
        platform.shutdown()
        assertEquals(echo.exitCode(), Some(1))
      })
    })
  }
}
