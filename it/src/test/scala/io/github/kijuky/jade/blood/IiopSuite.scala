package io.github.kijuky.jade.blood

import jade.core.AID
import jade.lang.acl.ACLMessage
import munit.FunSuite

import scala.util.Using

/** IIOP の MTP で、オリジナルの JADE の ORB とやり取りします。 */
class IiopSuite extends FunSuite {
  private def request(to: AID, content: String): ACLMessage = {
    val message = ACLMessage(ACLMessage.REQUEST)
    message.addReceiver(to)
    message.setContent(content)
    message
  }

  /** プラットフォーム `net` の Blood のエージェント `name` です。 */
  private def blood(name: String, address: String): AID = {
    val id = AID(s"$name@net", AID.ISGUID)
    id.addAddresses(address)
    id
  }

  private def withLead(
      port: Int = JadePlatform.freePort()
  )(body: Program => Unit): Unit =
    Using.resource(
      Joining.lead(
        JadePlatform.freePort(),
        "blood",
        Map("JADE_IIOP" -> port.toString)
      )
    )(body)

  /** JADE の側に、IIOP の MTP を開けます。 */
  private def withJade(body: JadePlatform => Unit): Unit =
    Using.resource(JadePlatform())(platform => {
      val address = Doors(platform, "Main-Container").open(None, Doors.Iiop)
      assert(address.exists(_.startsWith("IOR:")), address)
      body(platform)
    })

  /** Blood の MTP の IOR です。JADE は、32767 より大きいポートの `corbaloc` を読めません。 */
  private def ior(lead: Program): String =
    lead.output
      .collectFirst({ case s"${_}opened IOR:$hex" => s"IOR:$hex" })
      .getOrElse(fail("MTP が開いていません"))

  test("ほかのプラットフォームの JADE と、両方向でやり取りする") {
    withLead()(lead => {
      withJade(platform => {
        val to = blood("blood", ior(lead))
        platform.tell(request(to, "hi"))
        val answer = platform.next().getOrElse(fail("返事がありません"))
        assertEquals(answer.getContent, "heard:hi")
        assertEquals(answer.getSender.getName, "blood@net")
        // 返事に付いてきたアドレス（IOR）へ
        val address = answer.getSender.getAddressesArray
        assert(address.exists(_.startsWith("IOR:")), address.toSeq)
        platform.tell(request(answer.getSender, "kanji"))
        assertEquals(platform.nextContent(), Some("日本語😀"))
        val content = "x" * 200000
        platform.tell(request(answer.getSender, content))
        assertEquals(platform.nextContent(), Some(s"heard:$content"))
        assert(!lead.output.exists(_.contains("declined")), lead.output)
      })
    })
  }

  test("居ない相手への送信は、AMS の名前の FAILURE で返る") {
    withLead()(lead => {
      withJade(platform => {
        platform.tell(request(blood("nobody", ior(lead)), "hi"))
        val answer = platform.next().getOrElse(fail("通知がありません"))
        assertEquals(answer.getPerformative, ACLMessage.FAILURE)
        assertEquals(answer.getSender.getName, "ams@net")
      })
    })
  }

  test("動いている Blood のコンテナーに、IIOP の MTP を足したり、外したりする") {
    val port = JadePlatform.freePort()
    val to =
      blood("blood", s"corbaloc::127.0.0.1:$port/jade-on-blood")
    withLead(port)(_ => {
      Using.resource(JadePlatform(joining = Joining.Full))(platform => {
        Using.resource(Joining.Full.probe(platform.port, "far"))(_ => {
          val doors = Doors(platform, "Container-1")
          val mine = s"corbaloc::127.0.0.1:${JadePlatform.freePort()}/x"
          val address = doors.open(Some(mine), Doors.Iiop)
          assert(address.exists(_.startsWith("IOR:")), address)
          // JADE のエージェントが、Blood のコンテナーの MTP を通して話す
          platform.tell(request(to, "kanji"))
          assertEquals(platform.nextContent(), Some("日本語😀"))
          assertEquals(address.flatMap(doors.close), Right(()))
          platform.tell(request(to, "hi"))
          assertEquals(
            platform.next().map(_.getPerformative),
            Some(ACLMessage.FAILURE)
          )
        })
      })
    })
  }
}
