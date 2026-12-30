package io.github.kijuky.jade.blood

import munit.FunSuite

import java.time.Duration
import scala.util.Using

/** Blood で書いたメインコンテナーの AMS と DF を、JADE のエージェントが、JADE の `AMSService` と `DFService` で使います。 */
class YellowSuite extends FunSuite {
  test("登録、検索、購読、取り消しができる") {
    Using.resource(BloodPlatform())(platform => {
      val (seller, buyer) = (Yellow(), Yellow())
      platform.host("seller", seller)
      platform.host("buyer", buyer)
      assertEquals(
        buyer.neighbours(),
        Right(Set("ams", "df", "lead", "tester", "seller", "buyer"))
      )
      buyer.subscribe("book")
      assertEquals(seller.register("book"), Right(()))
      assertEquals(buyer.news(), Some(("seller", true)))
      assertEquals(
        buyer.search("book"),
        Right(Seq(("seller", "2")))
      )
      assert(seller.register("book").left.exists(_.contains("already")))
      assertEquals(seller.deregister(), Right(()))
      assertEquals(buyer.news(), Some(("seller", false)))
      assertEquals(buyer.search("book"), Right(Nil))
    })
  }

  test("期限の過ぎた登録は、見つからなくなる") {
    Using.resource(BloodPlatform())(platform => {
      val seller = Yellow()
      platform.host("seller", seller)
      assertEquals(
        seller.register("book", Some(Duration.ofSeconds(2))),
        Right(())
      )
      assertEquals(seller.search("book").map(_.size), Right(1))
      Thread.sleep(2500)
      assertEquals(seller.search("book").map(_.size), Right(0))
    })
  }

  test("購読している相手のコンテナーが止まっていても、ほかの相手に応える") {
    Using.resource(BloodPlatform())(platform => {
      Using.resource(Joining.Full.probe(platform.port, "sleeper"))(member => {
        platform.tell("sleeper", "df subscribe book")
        assertEquals(platform.nextContent(), Some("watching"))
        val seller = Yellow()
        platform.host("seller", seller)
        member.freeze()
        assertEquals(seller.register("book"), Right(()))
        assertEquals(seller.search("book").map(_.size), Right(1))
        member.thaw()
        assertEquals(platform.nextContent(), Some("news:seller:book:本屋"))
      })
    })
  }
}
