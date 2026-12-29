package io.github.kijuky.jade.blood

import jade.core.AID
import jade.core.Agent
import jade.core.behaviours.CyclicBehaviour
import jade.core.behaviours.TickerBehaviour
import jade.lang.acl.ACLMessage

/** 1 つ目の引数のエージェントに、2 つ目の引数を送り続け、返事を標準出力に書く、JADE のエージェント。
  *
  * 1 つ目の引数に `@` があれば、トピックなどの、完全な名前とみなします。
  */
class Asker extends Agent {
  override def setup(): Unit = {
    val Seq(name, content) = getArguments.toSeq.map(_.toString): @unchecked
    addBehaviour(new TickerBehaviour(this, 500) {
      override def onTick(): Unit = {
        val message = ACLMessage(ACLMessage.REQUEST)
        message.addReceiver(AID(name, name.contains('@')))
        message.setContent(content)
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
