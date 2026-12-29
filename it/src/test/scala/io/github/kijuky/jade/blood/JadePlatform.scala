package io.github.kijuky.jade.blood

import jade.Boot
import jade.content.AgentAction
import jade.content.ContentManager
import jade.content.lang.sl.SLCodec
import jade.content.onto.Ontology
import jade.content.onto.basic.Action
import jade.content.onto.basic.Result
import jade.core.AID
import jade.core.ProfileImpl
import jade.core.Runtime
import jade.domain.FIPAAgentManagement.DFAgentDescription
import jade.domain.FIPAAgentManagement.FIPAManagementOntology
import jade.domain.FIPAAgentManagement.Search
import jade.domain.FIPAAgentManagement.SearchConstraints
import jade.domain.FIPAAgentManagement.ServiceDescription
import jade.domain.JADEAgentManagement.JADEManagementOntology
import jade.domain.JADEAgentManagement.KillAgent
import jade.domain.JADEAgentManagement.ShutdownPlatform
import jade.lang.acl.ACLMessage
import jade.wrapper.AgentContainer

import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import scala.util.Using

/** この JVM で動かす、本物の JADE のメインコンテナーと、テストの話し相手のエージェント。 */
class JadePlatform extends AutoCloseable {
  val port: Int = JadePlatform.freePort()
  private val heard = LinkedBlockingQueue[ACLMessage]()
  private val main: AgentContainer =
    Runtime
      .instance()
      .createMainContainer(
        ProfileImpl(Boot.parseCmdLineArgs(JadePlatform.options(port).toArray))
      )
  private val correspondent =
    main.createNewAgent(
      "tester",
      classOf[Correspondent].getName,
      Array[AnyRef](heard)
    )
  correspondent.start()
  // 最後の BackEnd まで終わると開く
  private val ended = CountDownLatch(1)
  Runtime.instance().invokeOnTermination(() => ended.countDown())

  /** 話し相手から送ります。 */
  def tell(message: ACLMessage): Unit =
    correspondent.putO2AObject(message, false)

  def tell(
      name: String,
      content: String,
      performative: Int = ACLMessage.REQUEST
  ): Unit = {
    val message = ACLMessage(performative)
    message.addReceiver(AID(name, AID.ISLOCALNAME))
    message.setContent(content)
    tell(message)
  }

  /** 話し相手に次に届くメッセージです。 */
  def next(seconds: Long = 20): Option[ACLMessage] =
    Option(heard.poll(seconds, TimeUnit.SECONDS))

  def nextContent(seconds: Long = 20): Option[String] =
    next(seconds).map(_.getContent)

  /** AMS に頼んで、エージェントを消します。 */
  def killAgent(name: String): Unit = {
    val kill = KillAgent()
    kill.setAgent(AID(name, AID.ISLOCALNAME))
    askAms(kill)
  }

  /** AMS に頼んで、プラットフォームごと終わらせます。 */
  def shutdown(): Unit = askAms(ShutdownPlatform())

  /** DF に登録されている、`kind` のサービスを探します。 */
  def searchDf(kind: String): Seq[DFAgentDescription] = {
    val service = ServiceDescription()
    service.setType(kind)
    val template = DFAgentDescription()
    template.addServices(service)
    val search = Search()
    search.setDescription(template)
    search.setConstraints(SearchConstraints())
    val manager = ask("df", FIPAManagementOntology.getInstance, search)
    val reply = next().getOrElse(throw AssertionError("DF の返事がありません"))
    manager
      .extractContent(reply)
      .asInstanceOf[Result]
      .getItems
      .toArray
      .toSeq
      .collect({ case found: DFAgentDescription => found })
  }

  private def askAms(action: AgentAction): Unit =
    ask("ams", JADEManagementOntology.getInstance, action)

  private def ask(
      name: String,
      ontology: Ontology,
      action: AgentAction
  ): ContentManager = {
    val to = AID(name, AID.ISLOCALNAME)
    val codec = SLCodec()
    val manager = ContentManager()
    manager.registerLanguage(codec)
    manager.registerOntology(ontology)
    val request = ACLMessage(ACLMessage.REQUEST)
    request.addReceiver(to)
    request.setLanguage(codec.getName)
    request.setOntology(ontology.getName)
    manager.fillContent(request, Action(to, action))
    tell(request)
    manager
  }

  /** 終わり切るのを待ちます。JADE は JVM ごとの状態を持つので、待たないと、次のテストのプラットフォームが起動に失敗します。 */
  override def close(): Unit = {
    if (ended.getCount > 0) {
      shutdown()
    }
    if (!ended.await(20, TimeUnit.SECONDS)) {
      throw AssertionError("JADE が終わりません")
    }
  }
}

object JadePlatform {
  def freePort(): Int =
    Using.resource(ServerSocket(0, 1, InetAddress.getLoopbackAddress))(
      _.getLocalPort
    )

  /** メインコンテナーの起動の引数です。 */
  def options(port: Int): Seq[String] =
    Seq(
      "-host",
      "127.0.0.1",
      "-port",
      port.toString,
      "-local-host",
      "127.0.0.1",
      "-nomtp",
      "-services",
      "jade.core.event.NotificationService;jade.core.messaging.TopicManagementService",
      "-file-dir",
      s"${Files.createTempDirectory("jade")}/"
    )
}
