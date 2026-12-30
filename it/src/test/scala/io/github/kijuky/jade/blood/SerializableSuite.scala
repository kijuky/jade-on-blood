package io.github.kijuky.jade.blood

import jade.lang.acl.ACLMessage
import munit.FunSuite

import java.time.LocalDate
import java.util.ArrayList as JavaList
import java.util.Date
import java.util.HashMap as JavaMap
import java.util.LinkedHashMap
import java.util.LinkedList
import java.util.TreeMap
import java.util.TreeSet
import scala.util.Using

/** `setContentObject` で載せた Java のオブジェクトを、Blood が読み、書き直して返します。 */
class SerializableSuite extends FunSuite {
  import SerializableSuite.*

  private def list(items: AnyRef*): JavaList[AnyRef] = {
    val made = JavaList[AnyRef]()
    items.foreach(made.add)
    made
  }

  private def withProbe(
      body: (java.io.Serializable => Option[ACLMessage]) => Unit
  ): Unit =
    Using.resource(JadePlatform())(platform => {
      Using.resource(Program.probe(platform.port, "blood"))(_ => {
        body(value => {
          val message = ACLMessage(ACLMessage.INFORM)
          message.addReceiver(
            jade.core.AID("blood", jade.core.AID.ISLOCALNAME)
          )
          message.setContentObject(value)
          platform.tell(message)
          platform.next()
        })
      })
    })

  test("よく使う型は、書き直しても Java で同じ値に読める") {
    val shared = list("同じもの")
    val map = JavaMap[AnyRef, AnyRef]()
    (1 to 100).foreach(i => map.put(s"k$i", Int.box(i)))
    val values: Seq[java.io.Serializable] =
      Seq(
        "日本語と😀と\u0000",
        "x" * 70000,
        Int.box(Int.MinValue),
        Long.box(Long.MaxValue),
        Double.box(-0.1),
        Boolean.box(true),
        Date(1234567890123L),
        map,
        list(null, "a", Int.box(1), Int.box(2), list(), shared, shared)
      )
    withProbe(ask => {
      values.foreach(value =>
        assertEquals(ask(value).map(_.getContentObject), Some(value))
      )
      val bytes = Array[Byte](0, -1, 127)
      val back = ask(bytes).map(_.getContentObject)
      assertEquals(
        back.collect({ case found: Array[Byte] => found.toSeq }),
        Some(bytes.toSeq)
      )
    })
  }

  test("似た型は、代表の型として返る") {
    val map = LinkedHashMap[String, String]()
    map.put("k", "v")
    withProbe(ask => {
      Seq[(java.io.Serializable, AnyRef)](
        LinkedList(list("a", "b")) -> list("a", "b"),
        TreeSet(list("b", "a")) -> list("a", "b"),
        TreeMap(map) -> JavaMap(map),
        map -> JavaMap(map),
        java.util.List.of("a").asInstanceOf[java.io.Serializable] -> list("a"),
        Short.box(-2) -> Int.box(-2),
        Char.box('あ') -> "あ"
      ).foreach((sent, expected) =>
        assertEquals(
          ask(sent).map(_.getContentObject.asInstanceOf[AnyRef]),
          Some(expected)
        )
      )
    })
  }

  test("自分で作ったクラスも、項目に分けて読める") {
    val name = classOf[Order].getName
    withProbe(ask => {
      assertEquals(
        ask(Order(3, "本", list("a", "b"))).map(_.getContent),
        Some(s"$name(quantity=3,tags=[a,b],title=本)")
      )
      assertEquals(
        ask(Thread.State.NEW).map(_.getContent),
        Some("java.lang.Thread$State.NEW")
      )
    })
  }

  test("知らない並びのクラスは拒否し、エージェントは続く") {
    withProbe(ask => {
      val answer = ask(LocalDate.of(2026, 12, 29)).map(_.getContent)
      assert(answer.exists(_.contains("java.time.Ser")), answer)
      assertEquals(
        ask("still here").map(_.getContentObject),
        Some("still here")
      )
    })
  }
}

object SerializableSuite {
  @SerialVersionUID(1L)
  final case class Order(quantity: Int, title: String, tags: JavaList[AnyRef])
}
