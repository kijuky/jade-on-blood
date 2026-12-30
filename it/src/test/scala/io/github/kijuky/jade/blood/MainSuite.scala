package io.github.kijuky.jade.blood

import jade.core.Agent
import jade.lang.acl.ACLMessage
import jade.wrapper.StaleProxyException
import munit.FunSuite

import scala.util.Using

/** Blood で書いたメインコンテナーに、オリジナルの JADE の通常のコンテナーが参加します。 */
class MainSuite extends FunSuite {
  private val topics = Map("JADE_TOPICS" -> "1")

  private def withMain(body: (Int, Program, JadeGuest) => Unit): Unit = {
    val port = JadePlatform.freePort()
    Using.resource(Joining.lead(port, "blood"))(blood => {
      Using.resource(JadeGuest(port))(guest => body(port, blood, guest))
    })
  }

  test("JADE のコンテナーが参加し、メインコンテナーのエージェントと、両方向でやり取りする") {
    withMain((_, _, guest) => {
      assertEquals(guest.name, "Container-1")
      guest.tell("blood", "hi")
      val answer = guest.next().getOrElse(fail("返事がありません"))
      assertEquals(answer.getSender.getName, "blood@net")
      assertEquals(answer.getContent, "heard:hi")
      guest.tell("blood", "kanji")
      assertEquals(guest.nextContent(), Some("日本語😀"))
    })
  }

  test("JADE のコンテナーどうしも、名前とロケーションを尋ね合って、直接やり取りする") {
    withMain((port, _, guest) => {
      Using.resource(Program.peer(port, "tester", "hello"))(peer => {
        assertEquals(guest.nextContent(), Some("hello"))
        guest.tell("asker", "hi")
        peer.await("heard hi from tester")
      })
    })
  }

  test("Blood の通常のコンテナーも参加し、JADE のコンテナーとやり取りする") {
    withMain((port, _, guest) => {
      Using.resource(Joining.Full.probe(port, "member"))(_ => {
        guest.tell("member", "hi")
        assertEquals(guest.nextContent(), Some("heard:hi"))
        Using.resource(Program.peer(port, "member", "hello"))(peer => {
          peer.await("heard heard:hello from member")
        })
      })
    })
  }

  test("同じ名前のエージェントは拒否し、前からいるほうが続く") {
    withMain((port, _, guest) => {
      intercept[StaleProxyException] {
        guest.host("blood", Agent())
      }
      // 大文字と小文字は区別しない
      Using.resource(Joining.Full.startProbe(port, "Blood"))(member => {
        member.await("jade.core.NameClashException")
      })
      guest.tell("blood", "hi")
      assertEquals(guest.nextContent(), Some("heard:hi"))
    })
  }

  test("コンテナーが落ちると、そこに居たエージェントの名前が空く") {
    withMain((port, blood, guest) => {
      Using.resource(Program.peer(port, "tester", "hello"))(peer => {
        assertEquals(guest.nextContent(), Some("hello"))
        peer.crash()
        blood.await("container Container-2 left")
      })
      guest.tell("asker", "anyone?")
      val answers = Iterator.continually(guest.next()).flatten
      val failure = answers.find(_.getPerformative == ACLMessage.FAILURE)
      assertEquals(failure.map(_.getSender.getLocalName), Some("ams"))
      Using.resource(Joining.Full.probe(port, "asker"))(_ => {
        guest.tell("asker", "hi")
        assertEquals(guest.nextContent(), Some("heard:hi"))
      })
    })
  }

  test("居ない相手への送信は、AMS の名前の FAILURE で返る") {
    withMain((_, _, guest) => {
      guest.tell("nobody", "hi")
      val answer = guest.next().getOrElse(fail("通知がありません"))
      assertEquals(answer.getPerformative, ACLMessage.FAILURE)
      assertEquals(answer.getSender.getName, "ams@net")
    })
  }

  test("あとから参加したコンテナーにも、前からの購読が伝わり、購読した側が終わると消える") {
    withMain((port, blood, guest) => {
      guest.tell("blood", "topic subscribe news")
      assertEquals(guest.nextContent(), Some("done"))
      val topic = "news@TOPIC_"
      Using.resource(Program.peer(port, topic, "hello"))(peer => {
        peer.await("heard heard:hello from blood")
      })
      Using.resource(Joining.Full.probe(port, "reader", topics))(_ => {
        guest.tell("reader", "topic subscribe other")
        assertEquals(guest.nextContent(), Some("done"))
        guest.tellTopic("other", "x")
        assertEquals(guest.nextContent(), Some("heard:x"))
      })
      blood.await("container Container-3 left")
      guest.tellTopic("other", "y")
      assertEquals(guest.nextContent(seconds = 2), None)
    })
  }

  test("溜まってまとめて届くメッセージも、順番どおりに受け取る") {
    withMain((_, blood, guest) => {
      blood.freeze()
      val contents = (1 to 300).map(n => s"m$n")
      contents.foreach(guest.tell("blood", _))
      blood.thaw()
      val answers = contents.map(_ => guest.nextContent())
      assertEquals(answers.flatten, contents.map("heard:" + _))
    })
  }

  test("メインコンテナーが起動し直すと、Blood の通常のコンテナーは参加し直す") {
    val port = JadePlatform.freePort()
    val alert = Map("JADE_KEEP_ALIVE_MS" -> "500")
    Using.resource(Joining.lead(port, "blood"))(first => {
      Using.resource(Joining.Full.probe(port, "member", alert))(member => {
        first.crash()
        member.await("no main container")
        Using.resource(Joining.lead(port, "blood"))(_ => {
          member.await("joined net as Container-1")
          Using.resource(JadeGuest(port))(guest => {
            guest.tell("member", "hi")
            assertEquals(guest.nextContent(), Some("heard:hi"))
          })
        })
      })
    })
  }
}
