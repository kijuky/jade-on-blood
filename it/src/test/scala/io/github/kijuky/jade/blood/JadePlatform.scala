package io.github.kijuky.jade.blood

import jade.Boot
import jade.content.AgentAction
import jade.content.ContentManager
import jade.content.lang.sl.SLCodec
import jade.content.onto.Ontology
import jade.content.onto.basic.Action
import jade.content.onto.basic.Result
import jade.core.AID
import jade.core.ContainerID
import jade.core.ProfileImpl
import jade.core.Runtime
import jade.domain.FIPAAgentManagement.AMSAgentDescription
import jade.domain.FIPAAgentManagement.DFAgentDescription
import jade.domain.FIPAAgentManagement.FIPAManagementOntology
import jade.domain.FIPAAgentManagement.Modify
import jade.domain.FIPAAgentManagement.Search
import jade.domain.FIPAAgentManagement.SearchConstraints
import jade.domain.FIPAAgentManagement.ServiceDescription
import jade.domain.JADEAgentManagement.CreateAgent
import jade.domain.JADEAgentManagement.JADEManagementOntology
import jade.domain.JADEAgentManagement.KillAgent
import jade.domain.JADEAgentManagement.KillContainer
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

/** この JVM で動かす、本物の JADE のメインコンテナーと、テストの話し相手のエージェント。`keys` を渡すと、TLS で待ち受けます。
  */
class JadePlatform(keys: Option[KeyStore] = None) extends AutoCloseable {

  val port: Int = JadePlatform.freePort()

  /** `BEManagementService` の口です。接続の一時休止を受け付けるのは、こちらだけです。 */
  val restfulPort: Int = JadePlatform.freePort()
  // JADE は、待ち受けを始めるときに読む
  keys.foreach(
    _.properties.foreach((name, value) => System.setProperty(name, value))
  )
  private val heard = LinkedBlockingQueue[ACLMessage]()
  private val main: AgentContainer =
    Runtime
      .instance()
      .createMainContainer(
        ProfileImpl(
          Boot.parseCmdLineArgs(
            (JadePlatform.options(port) ++
              JadePlatform.restful(restfulPort) ++
              keys.fold(Nil)(_ => JadePlatform.secure(port))).toArray
          )
        )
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

  private val firstBackEnd = ContainerID(s"BE-127.0.0.1_$port-1", null)

  /** AMS に頼んで、最初につながった FrontEnd の BackEnd を消します。済むと、話し相手に AMS の返事が届きます。 */
  def killBackEnd(): Unit = {
    val kill = KillContainer()
    kill.setContainer(firstBackEnd)
    askAms(kill)
  }

  /** AMS に頼んで、最初につながった FrontEnd にエージェントを作ります。済むと、話し相手に AMS の返事が届きます。 */
  def createAgent(name: String, kind: String, arguments: String*): Unit = {
    val create = CreateAgent()
    create.setAgentName(name)
    create.setClassName(kind)
    create.setContainer(firstBackEnd)
    arguments.foreach(create.addArguments)
    askAms(create)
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
    found("df", search).collect({ case entry: DFAgentDescription => entry })
  }

  /** AMS に頼んで、エージェントを止めたり動かしたりします。済むと、話し相手に AMS の返事が届きます。 */
  def setState(name: String, state: String): Unit = {
    val modify = Modify()
    modify.setDescription(JadePlatform.entry(name, Some(state)))
    ask("ams", FIPAManagementOntology.getInstance, modify)
  }

  /** AMS が知っている、エージェントの状態です。 */
  def stateOf(name: String): Option[String] = {
    val search = Search()
    search.setDescription(JadePlatform.entry(name, None))
    search.setConstraints(SearchConstraints())
    found("ams", search)
      .collectFirst({ case entry: AMSAgentDescription => entry.getState })
  }

  private def found(name: String, search: Search): Seq[AnyRef] = {
    val manager = ask(name, FIPAManagementOntology.getInstance, search)
    val reply = next().getOrElse(throw AssertionError(s"$name の返事がありません"))
    manager
      .extractContent(reply)
      .asInstanceOf[Result]
      .getItems
      .toArray
      .toSeq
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
  private def entry(name: String, state: Option[String]) = {
    val description = AMSAgentDescription()
    description.setName(AID(name, AID.ISLOCALNAME))
    state.foreach(description.setState)
    description
  }

  def freePort(): Int =
    Using.resource(ServerSocket(0, 1, InetAddress.getLoopbackAddress))(
      _.getLocalPort
    )

  private def restful(port: Int): Seq[String] = {
    val service = "jade_imtp_leap_nio_BEManagementService"
    Seq(
      s"-${service}_local-port",
      port.toString,
      s"-${service}_local-host",
      "127.0.0.1",
      s"-${service}_serversstartwait",
      "0",
      s"-${service}_ticktime",
      "100"
    )
  }

  /** 平文の代わりに、TLS で待ち受ける引数です。 */
  def secure(port: Int): Seq[String] =
    Seq("-icps", s"jade.imtp.leap.JICP.JICPSPeer($port)")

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
      "jade.core.event.NotificationService;jade.core.messaging.TopicManagementService;jade.imtp.leap.nio.BEManagementService",
      "-file-dir",
      s"${Files.createTempDirectory("jade")}/"
    )
}
