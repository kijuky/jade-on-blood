package io.github.kijuky.jade.blood

import jade.core.AID
import jade.lang.acl.ACLMessage
import munit.FunSuite

import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import scala.util.Using

/** Blood で書いたメインコンテナーが、HTTP の MTP で、ほかのプラットフォームとやり取りします。 */
class HttpSuite extends FunSuite {
  private val net = Outside("net")
  private val home = Outside("home")
  private val away = Outside("away")
  private val blood = net.agent("blood")

  private def withLead(more: (String, String)*)(body: Program => Unit): Unit =
    Using.resource(
      Joining.lead(
        JadePlatform.freePort(),
        "blood",
        Map("JADE_HTTP" -> net.port.toString) ++ more
      )
    )(body)

  private def request(to: AID, content: String): ACLMessage = {
    val message = ACLMessage(ACLMessage.REQUEST)
    message.addReceiver(to)
    message.setContent(content)
    message
  }

  private def ask(
      talker: JadeTalker,
      to: AID,
      content: String
  ): Option[(String, String)] = {
    talker.tell(request(to, content))
    talker.next().map(m => (m.getSender.getName, m.getContent))
  }

  private def letter(from: AID, content: String): Letter = {
    val message = request(blood, content)
    message.setSender(from)
    Letter(message)
  }

  test("ほかのプラットフォームの JADE と、両方向でやり取りする") {
    withLead()(_ => {
      Using.resource(JadePlatform(outside = Some(home)))(platform => {
        val from = "blood@net"
        assertEquals(ask(platform, blood, "hi"), Some((from, "heard:hi")))
        assertEquals(ask(platform, blood, "kanji"), Some((from, "日本語😀")))
        // JADE は、頼まないと ASCII のほかの文字を落とす
        val order = request(blood, "日本語")
        order.setDefaultEnvelope()
        order.getEnvelope.setPayloadEncoding("UTF-8")
        platform.tell(order)
        assertEquals(platform.nextContent(), Some("heard:日本語"))
      })
    })
  }

  test("居ない相手への送信は、AMS の名前の FAILURE で、ほかのプラットフォームへ返る") {
    withLead()(_ => {
      Using.resource(JadePlatform(outside = Some(home)))(platform => {
        platform.tell(request(net.agent("nobody"), "hi"))
        val answer = platform.next().getOrElse(fail("通知がありません"))
        assertEquals(answer.getPerformative, ACLMessage.FAILURE)
        assertEquals(answer.getSender.getName, "ams@net")
      })
    })
  }

  test("ほかのプラットフォームからは、AMS で調べられるが、動かすことはできない") {
    withLead()(_ => {
      Using.resource(JadePlatform(outside = Some(home)))(platform => {
        def ams(performative: Int, action: String): String = {
          val message =
            request(
              net.agent("ams"),
              s"((action (agent-identifier :name ams@net) $action))"
            )
          message.setLanguage("fipa-sl0")
          platform.tell(message)
          val answer = platform.next().getOrElse(fail("返事がありません"))
          assertEquals(answer.getPerformative, performative, answer.getContent)
          answer.getContent
        }
        assert(
          ams(ACLMessage.INFORM, "(get-description)").contains(net.address)
        )
        val found =
          ams(
            ACLMessage.INFORM,
            "(search (ams-agent-description) (search-constraints :max-results -1))"
          )
        assert(found.contains("blood@net"), found)
        Seq(
          "(kill-agent :agent (agent-identifier :name blood@net))",
          "(shutdown-platform)",
          "(register (ams-agent-description :name (agent-identifier :name x@home) :state active))"
        ).foreach(action => {
          assert(ams(ACLMessage.REFUSE, action).contains("unauthorised"))
        })
        assertEquals(
          ask(platform, blood, "hi"),
          Some(("blood@net", "heard:hi"))
        )
      })
    })
  }

  test("エンベロープに日本語があっても、受け取り、JADE の読めるエンベロープで返す") {
    withLead()(_ => {
      Using.resource(PostBox(away))(box => {
        assertEquals(letter(away.agent("花子"), "kanji").post(net), 200)
        val (envelope, message) = box.next()
        val to = envelope.getAllIntendedReceiver.next().asInstanceOf[AID]
        assertEquals(to.getName, "花子@away")
        assertEquals(envelope.getFrom.getName, "blood@net")
        assertEquals(message.getContent, "日本語😀")
      })
    })
  }

  test("壊れた XML と、外部エンティティーと、なりすましを拒否し、そのあとも続ける") {
    withLead()(blood => {
      val good = letter(away.agent("a"), "hi")
      Using.resource(ServerSocket(0, 1, InetAddress.getLoopbackAddress))(
        bait => {
          bait.setSoTimeout(1000)
          val url = s"http://127.0.0.1:${bait.getLocalPort}/x"
          val evil = good.envelope.replace("a@away", "&x;")
          val refused =
            Seq(
              good.envelope.dropRight(1),
              good.envelope.replace("</params>", ""),
              "envelope",
              s"""<!DOCTYPE envelope [<!ENTITY x SYSTEM "$url">]>$evil""",
              s"""<!DOCTYPE envelope SYSTEM "$url">${good.envelope}"""
            )
          refused.foreach(envelope => {
            assertEquals(good.copy(envelope = envelope).post(net), 406)
          })
          assertEquals(good.copy(payload = "(hello").post(net), 406)
          assertEquals(letter(net.agent("ams"), "hi").post(net), 406)
          intercept[SocketTimeoutException](bait.accept())
        }
      )
      Using.resource(PostBox(away))(box => {
        assertEquals(good.post(net), 200)
        assertEquals(box.next()._2.getContent, "heard:hi")
      })
      assert(blood.output.exists(_.contains("DTD is not allowed")))
    })
  }

  test("大きすぎるメッセージは拒否し、JADE の送信者には FAILURE が返る") {
    withLead("JADE_HTTP_MAX" -> "20000")(_ => {
      Using.resource(JadePlatform(outside = Some(home)))(platform => {
        platform.tell(request(blood, "x" * 30000))
        val answer = platform.next().getOrElse(fail("通知がありません"))
        assertEquals(answer.getPerformative, ACLMessage.FAILURE)
        assertEquals(answer.getSender.getName, "ams@home")
        val content = "x" * 10000
        assertEquals(
          ask(platform, blood, content),
          Some(("blood@net", s"heard:$content"))
        )
      })
    })
  }

  test("参加している JADE のコンテナーも、Blood の MTP を通して、ほかのプラットフォームとやり取りする") {
    val (main, other) = (JadePlatform.freePort(), JadePlatform.freePort())
    val http = Map("JADE_HTTP" -> net.port.toString)
    Using.resource(Joining.lead(main, "blood", http))(_ => {
      Using.resource(Program.platform(other, away))(_ => {
        Using.resource(Joining.Full.probe(other, "far"))(_ => {
          Using.resource(JadeGuest(main))(guest => {
            assertEquals(
              ask(guest, away.agent("far"), "kanji"),
              Some(("far@away", "日本語😀"))
            )
            val nowhere = Outside("nowhere").agent("x")
            guest.tell(request(nowhere, "hi"))
            val answer = guest.next().getOrElse(fail("通知がありません"))
            assertEquals(answer.getPerformative, ACLMessage.FAILURE)
          })
        })
      })
    })
  }

  test("JADE に参加した Blood の通常のコンテナーも、JADE の MTP になる") {
    withLead()(_ => {
      Using.resource(JadePlatform())(platform => {
        val http = Map("JADE_HTTP" -> home.port.toString)
        Using.resource(Joining.Full.probe(platform.port, "gate", http))(_ => {
          assertEquals(
            ask(platform, blood, "kanji"),
            Some(("blood@net", "日本語😀"))
          )
        })
      })
    })
  }
}
