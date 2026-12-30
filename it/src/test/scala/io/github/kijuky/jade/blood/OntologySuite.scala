package io.github.kijuky.jade.blood

import jade.content.AgentAction
import jade.content.ContentElementList
import jade.content.onto.basic.Action
import jade.content.onto.basic.Done
import jade.content.onto.basic.Result
import jade.core.AID
import jade.lang.acl.ACLMessage
import munit.FunSuite

import java.util.Date
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** Blood の型から書き出した語彙と、JADE の `BeanOntology` の語彙が、同じ中身を読み書きします。 */
class OntologySuite extends FunSuite {
  private val contents = TradeOntology.manager()

  private def agent(name: String) = AID(name, AID.ISLOCALNAME)

  private def item(tags: String*): Item = {
    val item = Item()
    item.title = "say \"hi\" \\ 日本 (1)"
    item.serial = 1L << 40
    item.price = 3.0
    item.tags = java.util.ArrayList(tags.asJava)
    item.fragile = true
    item.made = Date(1_709_168_523_004L)
    item.code = Array(0, -1, 34)
    item
  }

  private def assertSame(obtained: Item, expected: Item): Unit = {
    def facts(x: Item) = (
      x.title,
      x.serial,
      x.price,
      x.tags.asScala.toSeq,
      x.fragile,
      x.made,
      Option(x.code).map(_.toSeq)
    )
    assertEquals(facts(obtained), facts(expected))
  }

  /** 頼みを送り、答えの 2 つの式を返します。 */
  private def ask(platform: JadePlatform, act: AgentAction) = {
    val message = TradeOntology.message(ACLMessage.REQUEST)
    message.addReceiver(agent("blood"))
    contents.fillContent(message, Action(agent("blood"), act))
    platform.tell(message)
    val reply = platform.next().getOrElse(fail("返事がありません"))
    contents.extractContent(reply) match {
      case all: ContentElementList => (all.get(0), all.get(1))
      case other                   => fail(s"2 つの式ではありません: $other")
    }
  }

  private def withPlatform(body: JadePlatform => Unit): Unit =
    Using.resource(JadePlatform())(platform => {
      platform.host("keeper", TradeOntology.Keeper(item("kept")))
      Using.resource(Program.probe(platform.port, "blood"))(_ => body(platform))
    })

  test("JADE の頼みを読んで答え、JADE に尋ねる") {
    withPlatform(platform => {
      val sell = Sell()
      sell.item = item("a b", "true", "")
      sell.buyer = agent("keeper")
      ask(platform, sell) match {
        case (done: Done, owns: Owns) =>
          done.getAction match {
            case action: Action =>
              assertSame(
                action.getAction.asInstanceOf[Sell].item,
                item("a b", "true", "")
              )
            case other => fail(s"頼みではありません: $other")
          }
          assertEquals(owns.owner, agent("keeper"))
          assertSame(owns.item, item("a b", "true", ""))
        case other => fail(s"思った答えではありません: $other")
      }

      // なくてもよい項目を、省く
      val plain = Item()
      plain.title = "plain"
      val inspect = Inspect()
      inspect.item = plain
      ask(platform, inspect) match {
        case (result: Result, owns: Owns) =>
          val seen = result.getValue.asInstanceOf[Item]
          assertEquals(seen.tags.asScala.toSeq, Seq("seen by blood"))
          assertEquals(owns.owner, agent("blood"))
          assertSame(owns.item, plain)
        case other => fail(s"思った答えではありません: $other")
      }

      platform.tell("blood", "owns keeper")
      assertEquals(
        platform.nextContent(),
        Some(s"${item().title} ${item().serial}")
      )
    })
  }
}
