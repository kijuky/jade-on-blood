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
import java.util.concurrent.ConcurrentHashMap
import scala.annotation.tailrec
import scala.util.Using

/** この JVM で動かす、本物の JADE のメインコンテナーと、テストの話し相手のエージェント。`keys` を渡すと、TLS で待ち受けます。`outside` を渡すと、ほかのプラットフォームともやり取りします。`joining` は、最初に参加する Blood のコンテナーの種類です。
  */
class JadePlatform(
    keys: Option[KeyStore] = None,
    outside: Option[Outside] = None,
    joining: Joining = Joining.Split
) extends JadeTalker {

  val port: Int = JadePlatform.freePort()

  /** `BEManagementService` の口です。接続の一時休止を受け付けるのは、こちらだけです。 */
  val restfulPort: Int = JadePlatform.freePort()
  // JADE は、待ち受けを始めるときに読む
  keys.foreach(
    _.properties.foreach((name, value) => System.setProperty(name, value))
  )
  override protected val container: AgentContainer =
    Runtime
      .instance()
      .createMainContainer(
        ProfileImpl(
          Boot.parseCmdLineArgs(
            (JadeOptions.main(port, outside) ++
              JadeOptions.restful(restfulPort) ++
              keys.fold(Nil)(_ => JadeOptions.secure(port))).toArray
          )
        )
      )
  begin()

  /** AMS に頼んで、エージェントを消します。 */
  def killAgent(name: String): Unit = {
    val kill = KillAgent()
    kill.setAgent(AID(name, AID.ISLOCALNAME))
    askAms(kill)
  }

  private val firstGuest = ContainerID(joining.container(port), null)

  /** AMS に頼んで、最初につながった FrontEnd の BackEnd を消します。済むと、話し相手に AMS の返事が届きます。 */
  def killBackEnd(): Unit = {
    val kill = KillContainer()
    kill.setContainer(firstGuest)
    askAms(kill)
  }

  /** AMS に頼んで、最初に参加したコンテナーにエージェントを作ります。済むと、話し相手に AMS の返事が届きます。 */
  def createAgent(name: String, kind: String, arguments: String*): Unit = {
    val create = CreateAgent()
    create.setAgentName(name)
    create.setClassName(kind)
    create.setContainer(firstGuest)
    arguments.foreach(create.addArguments)
    askAms(create)
  }

  /** AMS に頼んで、プラットフォームごと終わらせます。 */
  def shutdown(): Unit = askAms(ShutdownPlatform())

  override protected def stop(): Unit = shutdown()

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

  /** AMS の名簿から `name` が消えるのを待ちます。 */
  def awaitGone(name: String): Unit = {
    val gone =
      Iterator.continually(stateOf(name)).take(100).exists(state => {
        if (state.nonEmpty) {
          Thread.sleep(50)
        }
        state.isEmpty
      })
    if (!gone) {
      throw AssertionError(s"$name が終わりません")
    }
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
}

object JadePlatform {
  private def entry(name: String, state: Option[String]) = {
    val description = AMSAgentDescription()
    description.setName(AID(name, AID.ISLOCALNAME))
    state.foreach(description.setState)
    description
  }

  private val used = ConcurrentHashMap.newKeySet[Int]()

  /** 空いている口です。閉じてから渡すので、同じ番号がまた選ばれることがあります。一度渡したものは、渡しません。 */
  @tailrec
  def freePort(): Int = {
    val port =
      Using.resource(ServerSocket(0, 1, InetAddress.getLoopbackAddress))(
        _.getLocalPort
      )
    if (used.add(port)) port else freePort()
  }
}
