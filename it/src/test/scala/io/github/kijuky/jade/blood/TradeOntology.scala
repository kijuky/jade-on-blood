package io.github.kijuky.jade.blood

import jade.content.AgentAction
import jade.content.Concept
import jade.content.ContentManager
import jade.content.Predicate
import jade.content.abs.AbsIRE
import jade.content.abs.AbsPredicate
import jade.content.lang.sl.SLCodec
import jade.content.lang.sl.SLVocabulary
import jade.content.onto.BeanOntology
import jade.content.onto.annotations.AggregateSlot
import jade.content.onto.annotations.Slot
import jade.core.AID
import jade.core.Agent
import jade.core.behaviours.CyclicBehaviour
import jade.lang.acl.ACLMessage

import java.util.Date
import scala.annotation.meta.beanGetter
import scala.beans.BeanProperty
import scala.beans.BooleanBeanProperty

/** 結合テストの語彙です。JADE の `BeanOntology` が、クラスから書き出します。項目の並びは、Blood の側の型に合わせます。 */
class Item extends Concept {
  @(Slot @beanGetter)(position = 0, mandatory = true)
  @BeanProperty var title: String = ""
  @(Slot @beanGetter)(position = 1, mandatory = true)
  @BeanProperty var serial: Long = 0
  @(Slot @beanGetter)(position = 2)
  @BeanProperty var price: java.lang.Double = null
  @(Slot @beanGetter)(position = 3)
  @(AggregateSlot @beanGetter)(`type` = classOf[String])
  @BeanProperty var tags: java.util.List[String] = java.util.ArrayList()
  @(Slot @beanGetter)(position = 4)
  @BooleanBeanProperty var fragile: Boolean = false
  @(Slot @beanGetter)(position = 5)
  @BeanProperty var made: Date = null
  @(Slot @beanGetter)(position = 6, name = "bar-code")
  @BeanProperty var code: Array[Byte] = null
}

class Owns extends Predicate {
  @(Slot @beanGetter)(position = 0)
  @BeanProperty var owner: AID = null
  @(Slot @beanGetter)(position = 1)
  @BeanProperty var item: Item = null
}

class Sell extends AgentAction {
  @BeanProperty var item: Item = null
  @BeanProperty var buyer: AID = null
}

class Inspect extends AgentAction {
  @BeanProperty var item: Item = null
}

object TradeOntology extends BeanOntology("trade") {
  Seq(classOf[Item], classOf[Owns], classOf[Sell], classOf[Inspect])
    .foreach(kind => add(kind))

  /** この語彙と FIPA-SL を知っている `ContentManager` です。 */
  def manager(): ContentManager = {
    val manager = ContentManager()
    manager.registerLanguage(SLCodec())
    manager.registerOntology(this)
    manager
  }

  def message(performative: Int): ACLMessage = {
    val message = ACLMessage(performative)
    message.setLanguage(SLCodec().getName)
    message.setOntology(getName)
    message
  }

  /** `Owns` の `item` を尋ねられると、`item` を答えます。 */
  class Keeper(item: Item) extends Agent {
    override protected def setup(): Unit =
      addBehaviour(new CyclicBehaviour {
        private val contents = manager()
        override def action(): Unit =
          Option(receive()).fold(block())(ask => {
            val asked = contents.extractAbsContent(ask).asInstanceOf[AbsIRE]
            val owner = asked.getProposition.getAbsObject("owner")
            val answer = AbsPredicate(SLVocabulary.EQUALS)
            answer.set(SLVocabulary.EQUALS_LEFT, asked)
            answer.set(
              SLVocabulary.EQUALS_RIGHT,
              TradeOntology.fromObject(item).asInstanceOf[
                jade.content.abs.AbsConcept
              ]
            )
            val reply = ask.createReply()
            if (TradeOntology.toObject(owner) == getAID) {
              reply.setPerformative(ACLMessage.INFORM)
              contents.fillContent(reply, answer)
            } else reply.setPerformative(ACLMessage.REFUSE)
            send(reply)
          })
      })
  }
}
