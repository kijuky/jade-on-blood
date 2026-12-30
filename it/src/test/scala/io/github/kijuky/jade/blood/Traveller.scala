package io.github.kijuky.jade.blood

import jade.core.Agent
import jade.core.behaviours.CyclicBehaviour
import jade.lang.acl.ACLMessage

/** 受け取った数と、今いるコンテナーを答える、JADE のエージェント。数は、移っても、クローンになっても引き継ぎます。 */
class Traveller extends Agent {
  private var count = 0

  override def setup(): Unit = {
    addBehaviour(new CyclicBehaviour(this) {
      override def action(): Unit =
        Option(receive()) match {
          case Some(message) if message.getPerformative == ACLMessage.REQUEST =>
            count += 1
            val reply = message.createReply(ACLMessage.INFORM)
            reply.setContent(s"$count on ${here.getName}")
            send(reply)
          case Some(_) => ()
          case None    => block()
        }
    })
  }
}
