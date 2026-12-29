package io.github.kijuky.jade.blood

import munit.FunSuite

import scala.util.Using

/** Blood で書いたエージェントが、本物の JADE の DF を使います。 */
class DfSuite extends FunSuite {

  test("登録したサービスを、JADE からも Blood からも見つけられる") {
    Using.resource(JadePlatform())(platform => {
      Using.resource(Program.probe(platform.port, "seller"))(_ => {
        platform.tell("seller", "df register book-selling 本屋")
        assertEquals(platform.nextContent(), Some("done"))

        val found = platform.searchDf("book-selling")
        assertEquals(found.map(_.getName.getLocalName), Seq("seller"))

        Using.resource(Program.probe(platform.port, "buyer"))(_ => {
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
    Using.resource(JadePlatform())(platform => {
      Using.resource(Program.probe(platform.port, "seller"))(_ => {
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

  test("二重の登録は断られる") {
    Using.resource(JadePlatform())(platform => {
      Using.resource(Program.probe(platform.port, "seller"))(_ => {
        platform.tell("seller", "df register a a")
        assertEquals(platform.nextContent(), Some("done"))
        platform.tell("seller", "df register a a")
        val answer = platform.nextContent().getOrElse(fail("返事がありません"))
        assert(answer.startsWith("FAILURE"), answer)
        assert(answer.contains("already-registered"), answer)
      })
    })
  }
}
