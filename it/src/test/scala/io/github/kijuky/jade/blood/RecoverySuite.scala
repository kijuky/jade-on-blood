package io.github.kijuky.jade.blood

import munit.FunSuite

import java.nio.file.Files
import scala.util.Using

/** 落ちて起動し直した Blood のメインコンテナーに、残っているコンテナーが戻ります。 */
class RecoverySuite extends FunSuite {

  /** 同じ場所に残しながら動く、メインコンテナーです。エージェント `blood` もそこに居ます。 */
  private final class Lead {
    val port: Int = JadePlatform.freePort()
    private val store = Files.createTempDirectory("lead").toString

    def start(): Program =
      Joining.lead(port, "blood", Map("JADE_STORE" -> store))
  }

  /** JADE のコンテナーが参加してから、メインコンテナーを強制終了します。 */
  private def withFallen(lead: Lead)(body: Program => Unit): Unit =
    Using.resource(lead.start())(first => {
      Using.resource(Program.peer(lead.port, "blood", "hello"))(peer => {
        peer.await("heard heard:hello from blood")
        first.crash()
        body(peer)
      })
    })

  test("JADE のコンテナーが、エージェントごと戻る") {
    val lead = Lead()
    withFallen(lead)(peer => {
      Using.resource(lead.start())(second => {
        second.await("called Container-1 back")
        peer.await("heard heard:hello from blood")
        // もう 1 度落ちても、同じ
        second.crash()
        Using.resource(lead.start())(_ => {
          peer.await("heard heard:hello from blood")
        })
      })
    })
  }

  test("DF の登録と購読が続く") {
    val lead = Lead()
    Using.resource(lead.start())(first => {
      Using.resource(JadeGuest(lead.port))(guest => {
        val (seller, buyer) = (Yellow(), Yellow())
        guest.host("seller", seller)
        guest.host("buyer", buyer)
        buyer.subscribe("book")
        assertEquals(seller.register("book"), Right(()))
        assertEquals(buyer.news(), Some(("seller", true)))
        first.crash()
        Using.resource(lead.start())(second => {
          second.await("called Container-1 back")
          assertEquals(buyer.search("book"), Right(Seq(("seller", "2"))))
          assertEquals(seller.deregister(), Right(()))
          assertEquals(buyer.news(), Some(("seller", false)))
        })
      })
    })
  }

  Joining.values.foreach(joining => {
    test(s"Blood のコンテナーも、待たせずに戻る ($joining)") {
      val lead = Lead()
      Using.resource(lead.start())(first => {
        Using.resource(joining.probe(lead.port, "member"))(member => {
          first.crash()
          Using.resource(lead.start())(_ => {
            member.await("registering member again")
          })
        })
      })
    }
  })

  test("いっしょに落ちたコンテナーは、待たずに忘れる") {
    val lead = Lead()
    withFallen(lead)(_ => ())
    Using.resource(lead.start())(second => {
      second.await("Container-1 is gone")
      second.crash()
    })
    Using.resource(lead.start())(third => {
      Using.resource(Program.peer(lead.port, "blood", "again"))(peer => {
        peer.await("heard heard:again from blood")
        assert(!third.output.exists(_.contains("is gone")))
      })
    })
  }
}
