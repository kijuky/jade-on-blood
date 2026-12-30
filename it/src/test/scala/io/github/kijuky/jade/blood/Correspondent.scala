package io.github.kijuky.jade.blood

import jade.core.Agent
import jade.core.behaviours.CyclicBehaviour
import jade.lang.acl.ACLMessage

import java.util.concurrent.BlockingQueue
import java.util.concurrent.CountDownLatch

/** テストとメッセージをやり取りする、JADE のエージェント。
  *
  * 届いたメッセージを 1 つ目の引数のキューに入れ、O2A で渡されたメッセージを送ります。受け取れるようになると、2 つ目の引数の掛け金を外します。
  */
class Correspondent extends Agent {
  override def setup(): Unit = {
    setEnabledO2ACommunication(true, 0)
    val heard =
      getArguments.head.asInstanceOf[BlockingQueue[ACLMessage]]
    getArguments.last.asInstanceOf[CountDownLatch].countDown()
    addBehaviour(new CyclicBehaviour(this) {
      override def action(): Unit = {
        val received = Option(receive())
        received.foreach(heard.put)
        val order = Option(getO2AObject)
        order.foreach({ case message: ACLMessage => send(message) })
        if (received.isEmpty && order.isEmpty) {
          block()
        }
      }
    })
  }
}
