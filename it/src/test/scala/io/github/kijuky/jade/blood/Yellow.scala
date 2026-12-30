package io.github.kijuky.jade.blood

import jade.core.Agent
import jade.core.behaviours.OneShotBehaviour
import jade.domain.AMSService
import jade.domain.DFService
import jade.domain.FIPAAgentManagement.AMSAgentDescription
import jade.domain.FIPAAgentManagement.DFAgentDescription
import jade.domain.FIPAAgentManagement.Property
import jade.domain.FIPAAgentManagement.SearchConstraints
import jade.domain.FIPAAgentManagement.ServiceDescription
import jade.domain.FIPAException
import jade.lang.acl.ACLMessage
import jade.proto.SubscriptionInitiator

import java.time.Duration
import java.time.Instant
import java.util.Date
import java.util.concurrent.BlockingQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** JADE の `DFService` で DF を、`AMSService` で AMS を使う、JADE のエージェント。DF からの通知は、`heard` に入ります。 */
class Yellow extends Agent {
  private val heard: BlockingQueue[Seq[DFAgentDescription]] =
    LinkedBlockingQueue()

  /** 次の通知です。項目の名前と、サービスがあるかどうかです。 */
  def news(seconds: Long = 20): Option[(String, Boolean)] =
    Option(heard.poll(seconds, TimeUnit.SECONDS))
      .flatMap(_.headOption)
      .map(found => {
        (found.getName.getLocalName, found.getAllServices.hasNext)
      })

  /** エージェントのスレッドで `body` を動かし、その結果を待ちます。DF に拒否されたら、その理由です。 */
  private def run[A](body: => A): Either[String, A] = {
    val result = LinkedBlockingQueue[Either[String, A]]()
    addBehaviour(new OneShotBehaviour(this) {
      override def action(): Unit =
        try result.put(Right(body))
        catch { case e: FIPAException => result.put(Left(e.getMessage)) }
    })
    Option(result.poll(20, TimeUnit.SECONDS))
      .getOrElse(throw AssertionError("DF の返事がありません"))
  }

  def register(
      kind: String,
      lease: Option[Duration] = None
  ): Either[String, Unit] =
    run({
      val entry = Yellow.entry(kind)
      lease.foreach(time => {
        entry.setLeaseTime(Date.from(Instant.now().plus(time)))
      })
      val _ = DFService.register(this, entry)
    })

  def deregister(): Either[String, Unit] = run(DFService.deregister(this))

  /** 見つかったエージェントの名前と、サービスのバージョンです。 */
  def search(kind: String): Either[String, Seq[(String, String)]] =
    run(
      DFService
        .search(this, Yellow.entry(kind))
        .toSeq
        .map(found => {
          val service =
            found.getAllServices.next.asInstanceOf[ServiceDescription]
          val version = service.getAllProperties.next.asInstanceOf[Property]
          (found.getName.getLocalName, version.getValue.toString)
        })
    )

  /** JADE の `AMSService` で探した、動いているエージェントのすべての名前です。 */
  def neighbours(): Either[String, Set[String]] =
    run({
      val everyone = SearchConstraints()
      everyone.setMaxResults(-1L)
      AMSService
        .search(this, AMSAgentDescription(), everyone)
        .map(_.getName.getLocalName)
        .toSet
    })

  def subscribe(kind: String): Unit = {
    val request =
      DFService.createSubscriptionMessage(
        this,
        getDefaultDF,
        Yellow.entry(kind),
        null
      )
    addBehaviour(new SubscriptionInitiator(this, request) {
      override def handleInform(inform: ACLMessage): Unit =
        heard.put(DFService.decodeNotification(inform.getContent).toSeq)
    })
  }
}

object Yellow {
  private def entry(kind: String): DFAgentDescription = {
    val version = Property("version", "2")
    val service = ServiceDescription()
    service.setType(kind)
    service.setName("本屋")
    service.addProperties(version)
    val entry = DFAgentDescription()
    entry.addServices(service)
    entry
  }
}
