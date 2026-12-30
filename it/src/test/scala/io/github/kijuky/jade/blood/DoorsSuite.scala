package io.github.kijuky.jade.blood

import jade.core.AID
import jade.lang.acl.ACLMessage
import munit.FunSuite

import java.net.ConnectException
import scala.util.Using

/** 動いているコンテナーに、AMS から、ほかのプラットフォームの MTP を足したり、外したりします。 */
class DoorsSuite extends FunSuite {
  private val away = Outside("away")
  private val gate = Outside("net")

  private def letter(to: AID, content: String): Letter = {
    val message = ACLMessage(ACLMessage.REQUEST)
    message.setSender(away.agent("friend"))
    message.addReceiver(to)
    message.setContent(content)
    Letter(message)
  }

  /** MTP を開け、`to` とやり取りし、閉じて、また開けます。 */
  private def check(doors: Doors, to: AID): Unit =
    Using.resource(PostBox(away))(box => {
      def exchange(): Unit = {
        assertEquals(letter(to, "kanji").post(gate), 200)
        assertEquals(box.next()._2.getContent, "日本語😀")
      }
      assertEquals(doors.open(Some(gate.address)), Right(gate.address))
      exchange()
      val taken = doors.open(Some(gate.address))
      assert(taken.isLeft, taken)
      exchange()
      assertEquals(doors.close(gate.address), Right(()))
      intercept[ConnectException](letter(to, "hi").post(gate))
      val gone = doors.close(gate.address)
      assert(gone.isLeft, gone)
      assertEquals(doors.open(Some(gate.address)), Right(gate.address))
      exchange()
    })

  test("Blood のメインコンテナーに足す") {
    Using.resource(BloodPlatform())(platform => {
      check(Doors(platform, "Main-Container"), gate.agent("lead"))
      val doors = Doors(platform, "Main-Container")
      val unknown = doors.open(None, "example.Mtp")
      assert(unknown.left.exists(_.contains("example.Mtp")), unknown)
      assert(doors.open(Some("smtp://a:1/")).isLeft)
      assert(Doors(platform, "nowhere").open(None).isLeft)
      assertEquals(
        platform.lead.output.count(_.contains(s"opened ${gate.address}")),
        2
      )
    })
  }

  test("Blood のメインコンテナーから、JADE の通常のコンテナーに足す") {
    Using.resource(BloodPlatform())(platform => {
      check(Doors(platform, platform.name), gate.agent("lead"))
    })
  }

  test("JADE のメインコンテナーから、Blood の通常のコンテナーに足す") {
    Using.resource(JadePlatform(joining = Joining.Full))(platform => {
      Using.resource(Joining.Full.probe(platform.port, "blood"))(_ => {
        val to = AID("blood", AID.ISLOCALNAME)
        to.addAddresses(gate.address)
        check(Doors(platform, "Container-1"), to)
        // アドレスを任せると、JADE と同じアドレスになる
        assertEquals(
          Doors(platform, "Container-1").open(None),
          Right("http://127.0.0.1:7778/acc")
        )
      })
    })
  }
}
