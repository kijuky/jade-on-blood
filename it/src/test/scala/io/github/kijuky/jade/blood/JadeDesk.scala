package io.github.kijuky.jade.blood

import jade.content.AgentAction
import jade.content.ContentManager
import jade.content.lang.sl.SLCodec
import jade.content.onto.Ontology
import jade.content.onto.basic.Action
import jade.content.onto.basic.Result
import jade.core.AID
import jade.core.ContainerID
import jade.domain.FIPAAgentManagement.AMSAgentDescription
import jade.domain.FIPAAgentManagement.DFAgentDescription
import jade.domain.FIPAAgentManagement.Deregister
import jade.domain.FIPAAgentManagement.FIPAManagementOntology
import jade.domain.FIPAAgentManagement.Modify
import jade.domain.FIPAAgentManagement.Register
import jade.domain.FIPAAgentManagement.Search
import jade.domain.FIPAAgentManagement.SearchConstraints
import jade.domain.FIPAAgentManagement.ServiceDescription
import jade.domain.JADEAgentManagement.CreateAgent
import jade.domain.JADEAgentManagement.JADEManagementOntology
import jade.domain.JADEAgentManagement.KillAgent
import jade.domain.JADEAgentManagement.KillContainer
import jade.domain.JADEAgentManagement.QueryAgentsOnLocation
import jade.domain.JADEAgentManagement.QueryPlatformLocationsAction
import jade.domain.JADEAgentManagement.ShutdownPlatform
import jade.domain.JADEAgentManagement.WhereIsAgentAction
import jade.domain.mobility.CloneAction
import jade.domain.mobility.MobileAgentDescription
import jade.domain.mobility.MobilityOntology
import jade.domain.mobility.MoveAction
import jade.lang.acl.ACLMessage

/** 話し相手から、プラットフォームの AMS と DF に頼みごとをします。頼むのは、JADE のクラスで作ったものです。 */
trait JadeDesk extends JadeTalker {

  /** メインコンテナーのポートです。 */
  def port: Int

  /** 最初につながった Blood のコンテナーの、メインコンテナーから見た名前です。 */
  protected def member: String

  /** AMS に頼んで、エージェントを消します。 */
  def killAgent(name: String): Unit = {
    val kill = KillAgent()
    kill.setAgent(AID(name, AID.ISLOCALNAME))
    askAms(kill)
  }

  /** AMS に頼んで、コンテナーを終わらせます。済むと、話し相手に AMS の返事が届きます。 */
  def killContainer(name: String): Unit = {
    val kill = KillContainer()
    kill.setContainer(ContainerID(name, null))
    askAms(kill)
  }

  /** AMS に頼んで、最初につながった Blood のコンテナーを終わらせます。分割コンテナーなら、その BackEnd です。 */
  def killMember(): Unit = killContainer(member)

  /** AMS に頼んで、最初につながった Blood のコンテナーにエージェントを作ります。済むと、話し相手に AMS の返事が届きます。 */
  def createAgent(name: String, kind: String, arguments: String*): Unit =
    createAgentOn(member, name, kind, arguments*)

  def createAgentOn(
      container: String,
      name: String,
      kind: String,
      arguments: String*
  ): Unit = {
    val create = CreateAgent()
    create.setAgentName(name)
    create.setClassName(kind)
    create.setContainer(ContainerID(container, null))
    arguments.foreach(create.addArguments)
    askAms(create)
  }

  /** DF に登録されている、`kind` のサービスを探します。連合している DF も、`depth` の深さまで探します。 */
  def searchDf(kind: String, depth: Int = 0): Seq[DFAgentDescription] = {
    val service = ServiceDescription()
    service.setType(kind)
    val template = DFAgentDescription()
    template.addServices(service)
    val search = Search()
    search.setDescription(template)
    val constraints = SearchConstraints()
    constraints.setMaxResults(-1L)
    constraints.setMaxDepth(depth.toLong)
    search.setConstraints(constraints)
    found("df", search).collect({ case entry: DFAgentDescription => entry })
  }

  /** AMS に頼んで、エージェントを止めたり動かしたりします。済むと、話し相手に AMS の返事が届きます。 */
  def setState(name: String, state: String): Unit = {
    val modify = Modify()
    modify.setDescription(entry(name, Some(state)))
    ask("ams", FIPAManagementOntology.getInstance, modify)
  }

  /** AMS が知っている、エージェントの状態です。 */
  def stateOf(name: String): Option[String] = listed(name).map(_.getState)

  /** AMS が知っている、エージェントの所有者です。 */
  def ownerOf(name: String): Option[String] =
    listed(name).map(_.getOwnership)

  private def listed(name: String): Option[AMSAgentDescription] = {
    val search = Search()
    search.setDescription(entry(name, None))
    search.setConstraints(SearchConstraints())
    found("ams", search)
      .collectFirst({ case entry: AMSAgentDescription => entry })
  }

  /** AMS のレジストリから `name` が消えるのを待ちます。 */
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

  private def found(name: String, search: Search): Seq[AnyRef] =
    found(name, FIPAManagementOntology.getInstance, search)

  private def found(
      name: String,
      ontology: Ontology,
      action: AgentAction
  ): Seq[AnyRef] = {
    val key = java.util.UUID.randomUUID().toString
    val manager = ask(name, ontology, action, key)
    // 前の頼みの返事が、あとから届いていることがある
    val reply =
      Iterator
        .continually(next())
        .map(_.getOrElse(throw AssertionError(s"$name の返事がありません")))
        .find(_.getInReplyTo == key)
        .get
    manager
      .extractContent(reply)
      .asInstanceOf[Result]
      .getItems
      .toArray
      .toSeq
  }

  private def askJade(action: AgentAction): Seq[AnyRef] =
    found("ams", JADEManagementOntology.getInstance, action)

  /** AMS が知っている、コンテナーの名前です。 */
  def containers(): Seq[String] =
    askJade(QueryPlatformLocationsAction())
      .collect({ case id: ContainerID => id.getName })

  /** AMS が知っている、コンテナー `name` に居るエージェントです。 */
  def agentsOn(name: String): Set[String] = {
    val query = QueryAgentsOnLocation()
    query.setLocation(ContainerID(name, null))
    askJade(query).collect({ case agent: AID => agent.getLocalName }).toSet
  }

  /** AMS が知っている、エージェントのロケーションです。 */
  def whereIs(name: String): Option[String] = {
    val query = WhereIsAgentAction()
    query.setAgentIdentifier(AID(name, AID.ISLOCALNAME))
    askJade(query).collectFirst({ case id: ContainerID => id.getName })
  }

  private def journey(name: String, container: String) = {
    val journey = MobileAgentDescription()
    journey.setName(AID(name, AID.ISLOCALNAME))
    journey.setDestination(ContainerID(container, null))
    journey
  }

  /** AMS に頼んで、JADE のエージェントを、ほかのコンテナーへ移します。 */
  def moveAgent(name: String, container: String): Unit = {
    val move = MoveAction()
    move.setMobileAgentDescription(journey(name, container))
    val _ = ask("ams", MobilityOntology.getInstance, move)
  }

  /** AMS に頼んで、JADE のエージェントのクローン `twin` を、ほかのコンテナーに作ります。 */
  def cloneAgent(name: String, container: String, twin: String): Unit = {
    val copy = CloneAction()
    copy.setMobileAgentDescription(journey(name, container))
    copy.setNewName(twin)
    val _ = ask("ams", MobilityOntology.getInstance, copy)
  }

  /** AMS のレジストリに、よそのプラットフォームのエージェント `name` を載せるか、消します。 */
  def list(name: String, on: Boolean): Unit = {
    val listing = entry(name, None)
    listing.setName(AID(name, AID.ISGUID))
    listing.setState(AMSAgentDescription.ACTIVE)
    val action =
      if (on) {
        val register = Register()
        register.setDescription(listing)
        register
      } else {
        val deregister = Deregister()
        deregister.setDescription(listing)
        deregister
      }
    val _ = ask("ams", FIPAManagementOntology.getInstance, action)
  }

  /** AMS に頼んで、プラットフォームごと終わらせます。 */
  def shutdown(): Unit = askAms(ShutdownPlatform())

  def askAms(action: AgentAction): Unit =
    ask("ams", JADEManagementOntology.getInstance, action)

  private def ask(
      name: String,
      ontology: Ontology,
      action: AgentAction,
      key: String = ""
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
    if (key.nonEmpty) request.setReplyWith(key)
    manager.fillContent(request, Action(to, action))
    tell(request)
    manager
  }

  private def entry(name: String, state: Option[String]) = {
    val description = AMSAgentDescription()
    description.setName(AID(name, AID.ISLOCALNAME))
    state.foreach(description.setState)
    description
  }
}
