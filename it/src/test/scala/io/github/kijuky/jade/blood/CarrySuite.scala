package io.github.kijuky.jade.blood

import munit.FunSuite

import scala.util.Using

/** WASM のエージェントが、同じプラットフォームの Blood のコンテナーの間を、名前を変えずに移ります。 */
class CarrySuite extends FunSuite, WasmHosts {
  Lead.values.foreach(lead => {
    modules.foreach((language, module) => {
      test(s"$language のモジュールが、$lead のメインコンテナーのもとで、自分から移って戻る") {
        withHosts(lead, module)((desk, first, second) => {
          assertEquals(ask(desk, "add"), Some("count 1"))
          assertEquals(ask(desk, go(second.dock)), Some("arrived 1"))
          assertEquals(desk.whereIs("counter"), Some(second.container))
          assertEquals(ask(desk, "add"), Some("count 2"))
          assertEquals(ask(desk, go(first.dock)), Some("arrived 2"))
          assertEquals(desk.whereIs("counter"), Some(first.container))
          assertEquals(ask(desk, "add"), Some("count 3"))
          // 自分のいるコンテナーと、いない相手へは、移らない
          val here = "stayed 3 (reason already-present)"
          assertEquals(ask(desk, go(first.dock)), Some(here))
          val nowhere = s"nobody@${desk.platform}"
          val lost = "stayed 3 (reason unreachable)"
          assertEquals(ask(desk, go(nowhere)), Some(lost))
        })
      }
    })

    test(s"$lead の AMS に頼んで、移す、クローンを作る") {
      withHosts(lead, modules.last._2)((desk, first, second) => {
        assertEquals(ask(desk, "add"), Some("count 1"))
        desk.moveAgent("counter", second.container)
        desk.nextContent()
        assertEquals(desk.whereIs("counter"), Some(second.container))
        desk.cloneAgent("counter", first.container, "twin")
        desk.nextContent()
        assertEquals(desk.whereIs("twin"), Some(first.container))
        assertEquals(ask(desk, "add"), Some("count 2"))
        desk.tell("twin", "add")
        assertEquals(desk.nextContent(), Some("count 2"))
        assertEquals(ask(desk, "add"), Some("count 3"))
      })
    }

    test(s"$lead のもとで、何度も移る間に送っても、メッセージはなくならず、順番も変わらない") {
      withHosts(lead, modules.last._2)((desk, first, second) => {
        val rounds = 10
        val each = 20
        (1 to rounds).foreach(round => {
          (1 to each).foreach(_ => desk.tell("counter", "add"))
          desk.tell(
            "counter",
            go(if (round % 2 == 0) first.dock else second.dock)
          )
          (1 to each).foreach(_ => desk.tell("counter", "add"))
        })
        val heard =
          Seq.fill(rounds * (each * 2 + 1))(desk.nextContent().getOrElse(""))
        assertEquals(heard.count(_.startsWith("arrived")), rounds)
        assertEquals(
          heard.filter(_.startsWith("count")),
          (1 to rounds * each * 2).map(n => s"count $n")
        )
      })
    }
  })

  test("Java のエージェントと WASM のエージェントは、互いのコンテナーへ移らず、元の場所で続く") {
    val (_, module) = modules.last
    Lead.Jade.use(module)(desk => {
      withHost(desk, "counter", module)(site => {
        val here = site.container
        desk.host("traveller", Traveller())
        // JADE の AMS は、移れなかったことを通知しない
        desk.moveAgent("traveller", here)
        Thread.sleep(1000)
        desk.tell("traveller", "hi")
        val main = "Main-Container"
        assertEquals(desk.nextContent(), Some(s"1 on $main"))
        desk.moveAgent("counter", main)
        Thread.sleep(1000)
        assertEquals(ask(desk, "add"), Some("count 1"))
        assertEquals(desk.whereIs("counter"), Some(here))
      })
    })
  }

  test("許していないコンテナーへは移らず、元の場所で続く") {
    val (_, module) = modules.last
    Lead.Jade.use(module)(desk => {
      withHost(desk, "counter", module)(first => {
        withHost(desk, "", module, accepting = false)(second => {
          val stayed = Some("stayed 0 (reason not-allowed)")
          assertEquals(ask(desk, go(second.dock)), stayed)
          assertEquals(ask(desk, "add"), Some("count 1"))
          assertEquals(desk.whereIs("counter"), Some(first.container))
        })
      })
    })
  }

  /** 最初のコンテナーだけが、`relay` を通してつながります。移るのを頼み、ロケーションの書き換えの返事をなくします。 */
  private def withLostAnswer(body: (JadeDesk, Relay, Site, Site) => Unit) = {
    val (_, module) = modules.last
    Lead.Jade.use(module)(desk => {
      Using.resource(Relay(desk.port))(relay => {
        withHost(desk, "counter", module, through = Some(relay.port))(first => {
          withHost(desk, "", module)(second => {
            assertEquals(ask(desk, "add"), Some("count 1"))
            relay.isolateAfter("AgentMobility", "counter")
            desk.tell("counter", go(second.dock))
            while (!desk.whereIs("counter").contains(second.container)) {
              Thread.sleep(50)
            }
            body(desk, relay, first, second)
          })
        })
      })
    })
  }

  test("ロケーションの書き換えの返事がなくなっても、確かめて移り終える") {
    withLostAnswer((desk, relay, _, _) => {
      relay.unblock()
      assertEquals(desk.nextContent(), Some("arrived 1"))
      assertEquals(ask(desk, "add"), Some("count 2"))
    })
  }

  test("ロケーションの書き換えのあとで移動元が落ちたら、移動先が動かし始める") {
    withLostAnswer((desk, _, first, _) => {
      first.program.crash()
      assertEquals(desk.nextContent(), Some("arrived 1"))
      assertEquals(ask(desk, "add"), Some("count 2"))
    })
  }
}
