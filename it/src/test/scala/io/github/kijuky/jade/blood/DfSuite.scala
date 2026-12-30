package io.github.kijuky.jade.blood

import munit.FunSuite

import scala.util.Using

/** Blood で書いたエージェントが、オリジナルの JADE の DF を使います。 */
class DfSuite extends DfTests(JadePlatform(), Joining.Split) {

  test("接続が切れている間の通知も、再接続して届く") {
    Using.resource(JadePlatform())(platform => {
      Using.resource(Relay(platform.port))(relay => {
        Using.resource(Program.probe(relay.port, "buyer"))(_ => {
          Using.resource(Program.probe(platform.port, "seller"))(_ => {
            platform.tell("buyer", "df subscribe book")
            assertEquals(platform.nextContent(), Some("watching"))
            relay.cut(Side.values*)
            platform.tell("seller", "df register book 本屋")
            assertEquals(platform.nextContent(), Some("done"))
            assertEquals(
              platform.nextContent(),
              Some("news:seller:book:本屋")
            )
            assertEquals(platform.nextContent(seconds = 2), None)
          })
        })
      })
    })
  }
}

/** 同じことを、通常のコンテナーで確かめます。 */
class FullDfSuite extends DfTests(JadePlatform(), Joining.Full)

/** 同じことを、Blood のメインコンテナーの DF で確かめます。 */
class MainDfSuite extends DfTests(BloodPlatform(), Joining.Full)

abstract class DfTests(start: => JadeDesk, joining: Joining) extends FunSuite {

  test("登録したサービスを、JADE からも Blood からも見つけられる") {
    Using.resource(start)(platform => {
      Using.resource(joining.probe(platform.port, "seller"))(_ => {
        platform.tell("seller", "df register book-selling 本屋")
        assertEquals(platform.nextContent(), Some("done"))

        val found = platform.searchDf("book-selling")
        assertEquals(found.map(_.getName.getLocalName), Seq("seller"))

        Using.resource(joining.probe(platform.port, "buyer"))(_ => {
          platform.tell("buyer", "df search book-selling")
          assertEquals(
            platform.nextContent(),
            Some("seller:book-selling:本屋")
          )
        })
      })
    })
  }

  test("登録した内容を変えたり消したりできる") {
    Using.resource(start)(platform => {
      Using.resource(joining.probe(platform.port, "seller"))(_ => {
        val orders =
          Seq("register old a", "modify new b", "search old", "search new")
        val more = Seq("deregister", "search new")
        val answers =
          (orders ++ more).map(order => {
            platform.tell("seller", s"df $order")
            platform.nextContent()
          })
        assertEquals(
          answers.flatten,
          Seq("done", "done", "", "seller:new:b", "done", "")
        )
      })
    })
  }

  test("二重の登録は拒否される") {
    Using.resource(start)(platform => {
      Using.resource(joining.probe(platform.port, "seller"))(_ => {
        platform.tell("seller", "df register a a")
        assertEquals(platform.nextContent(), Some("done"))
        platform.tell("seller", "df register a a")
        val answer = platform.nextContent().getOrElse(fail("返事がありません"))
        assert(answer.startsWith("FAILURE"), answer)
        assert(answer.contains("already-registered"), answer)
      })
    })
  }

  test("購読すると、合うものの登録、変更、取り消しの通知が届く") {
    Using.resource(start)(platform => {
      Using.resource(joining.probe(platform.port, "seller"))(_ => {
        Using.resource(joining.probe(platform.port, "buyer"))(_ => {
          // 2 つのエージェントからの返事は、前後することがある
          def order(name: String, content: String, count: Int) = {
            platform.tell(name, content)
            Seq.fill(count)(platform.nextContent()).flatten.toSet
          }
          order("seller", "df register book 前から", 1)
          assertEquals(
            order("buyer", "df subscribe book", 2),
            Set("watching", "news:seller:book:前から")
          )
          assertEquals(
            order("seller", "df modify book 本屋", 2),
            Set("done", "news:seller:book:本屋")
          )
          // 購読の間も、ほかのメッセージに応える
          assertEquals(order("buyer", "hello", 1), Set("heard:hello"))
          assertEquals(
            order("seller", "df deregister", 2),
            Set("done", "news:seller")
          )
          assertEquals(order("seller", "df register cd a", 1), Set("done"))
          order("seller", "df deregister", 1)

          assertEquals(order("buyer", "df unsubscribe", 1), Set("done"))
          assertEquals(order("seller", "df register book b", 1), Set("done"))
          assertEquals(platform.nextContent(seconds = 2), None)
        })
      })
    })
  }
}
