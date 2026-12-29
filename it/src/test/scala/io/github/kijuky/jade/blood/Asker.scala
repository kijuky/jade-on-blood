package io.github.kijuky.jade.blood

import jade.core.AID
import jade.core.Agent
import jade.core.behaviours.CyclicBehaviour
import jade.core.behaviours.TickerBehaviour
import jade.lang.acl.ACLMessage

/** 引数の名前のエージェントに話しかけ続け、返事を標準出力に書く、JADE のエージェント。 */
class Asker extends Agent {
  override def setup(): Unit = {
    val name = getArguments.head.toString
    addBehaviour(new TickerBehaviour(this, 500) {
      override def onTick(): Unit = {
        val message = ACLMessage(ACLMessage.REQUEST)
        message.addReceiver(AID(name, AID.ISLOCALNAME))
        message.setContent("hello")
        send(message)
      }
    })
    addBehaviour(new CyclicBehaviour(this) {
      override def action(): Unit =
        Option(receive()) match {
          case Some(message) =>
            val from = message.getSender.getLocalName
            println(s"heard ${message.getContent} from $from")
          case None => block()
        }
    })
    println(s"${getLocalName} is ready")
  }
}
