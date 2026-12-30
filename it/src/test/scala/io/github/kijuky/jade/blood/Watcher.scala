package io.github.kijuky.jade.blood

import jade.content.onto.basic.Done
import jade.core.AID
import jade.core.behaviours.CyclicBehaviour
import jade.domain.introspection.*
import jade.lang.acl.ACLMessage
import jade.lang.acl.MessageTemplate
import jade.tools.ToolAgent

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import scala.annotation.tailrec

/** RMA や Sniffer と同じ土台で作った、画面のない監視の道具。届いた知らせを、短い文にして溜めます。
  *
  * `subscribes` なら、RMA と同じように AMS を購読します。
  */
class Watcher(subscribes: Boolean) extends ToolAgent {
  private val news = LinkedBlockingQueue[String]()

  override protected def toolSetup(): Unit = {
    if (subscribes) send(getSubscribe)
    val template = MessageTemplate.MatchOntology(IntrospectionOntology.NAME)
    addBehaviour(new CyclicBehaviour(this) {
      override def action(): Unit =
        Option(myAgent.receive(template)).fold(block())(message =>
          news.put(read(message))
        )
    })
  }

  private def read(message: ACLMessage): String =
    getContentManager.extractContent(message) match {
      case occurred: Occurred =>
        describe(occurred.getWhat.getWhat.asInstanceOf[Event])
      case _: Done => "started"
      case other   => other.toString
    }

  private def describe(event: Event): String = {
    def carried(
        from: AID,
        to: AID,
        message: jade.domain.introspection.ACLMessage
    ) = {
      val content =
        message.getPayload.split(":content").last.trim.stripSuffix(")")
      s"${from.getLocalName} ${to.getLocalName} $content"
    }
    val detail =
      event match {
        case e: AddedContainer   => e.getContainer.getName
        case e: RemovedContainer => e.getContainer.getName
        case e: AddedMTP         => s"${e.getAddress} ${e.getWhere.getName}"
        case e: BornAgent        =>
          s"${e.getAgent.getName} ${e.getWhere.getName} ${e.getState}"
        case e: DeadAgent =>
          s"${e.getAgent.getLocalName} ${e.getWhere.getName}"
        case e: SuspendedAgent =>
          s"${e.getAgent.getLocalName} ${e.getWhere.getName}"
        case e: ResumedAgent =>
          s"${e.getAgent.getLocalName} ${e.getWhere.getName}"
        case e: MovedAgent =>
          s"${e.getAgent.getLocalName} ${e.getFrom.getName} ${e.getTo.getName}"
        case e: KillContainerRequested => e.getContainer.getName
        case e: PlatformDescription    => e.getPlatform.getName
        case e: ChangedAgentState      =>
          s"${e.getAgent.getLocalName} ${e.getFrom.getName} ${e.getTo.getName}"
        case e: SentMessage => carried(e.getSender, e.getReceiver, e.getMessage)
        case e: PostedMessage =>
          carried(e.getSender, e.getReceiver, e.getMessage)
        case e: ReceivedMessage =>
          carried(e.getSender, e.getReceiver, e.getMessage)
        case _ => ""
      }
    s"${event.getName.toLowerCase} $detail".trim
  }

  /** `text` で始まる知らせが届くまで待ち、それまでに届いたものと合わせて返します。 */
  def await(text: String, seconds: Long = 20): Seq[String] = {
    @tailrec
    def loop(before: Seq[String]): Seq[String] =
      Option(news.poll(seconds, TimeUnit.SECONDS)) match {
        case Some(found) if found.startsWith(text) => before :+ found
        case Some(other)                           => loop(before :+ other)
        case None => throw AssertionError(s"知らせがありません: $text ($before)")
      }
    loop(Nil)
  }

  /** 少し待っても、何も届きません。 */
  def isQuiet: Boolean = Option(news.poll(2, TimeUnit.SECONDS)).isEmpty
}
