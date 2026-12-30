package io.github.kijuky.jade.blood

import jade.core.AID
import jade.core.Agent
import jade.domain.DFService
import jade.domain.FIPAAgentManagement.DFAgentDescription
import jade.domain.FIPAAgentManagement.FIPAManagementVocabulary
import jade.domain.FIPAAgentManagement.SearchConstraints
import jade.domain.FIPAAgentManagement.ServiceDescription
import jade.lang.acl.ACLMessage
import munit.FunSuite

import scala.util.Using

/** Blood のメインコンテナーの DF が、ほかのプラットフォームの JADE の DF と連合します。 */
class FederationSuite extends FunSuite {
  private val net = Outside("net")
  private val home = Outside("home")

  private def service(kind: String): DFAgentDescription = {
    val service = ServiceDescription()
    service.setType(kind)
    service.setName(kind)
    val description = DFAgentDescription()
    description.addServices(service)
    description
  }

  private def names(found: Seq[DFAgentDescription]): Set[String] =
    found.map(_.getName.getName).toSet

  /** `net` は Blood、`home` は JADE です。どちらにも `book` のサービスを 1 つ登録しておきます。 */
  private def withBoth(body: (JadePlatform, String => String) => Unit): Unit = {
    val port = JadePlatform.freePort()
    val http = Map("JADE_HTTP" -> net.port.toString)
    Using.resource(Joining.lead(port, "blood", http))(_ => {
      Using.resource(JadePlatform(outside = Some(home)))(platform => {
        def order(content: String): String = {
          val message = ACLMessage(ACLMessage.REQUEST)
          message.addReceiver(net.agent("blood"))
          message.setContent(content)
          platform.tell(message)
          platform.nextContent().getOrElse(fail("返事がありません"))
        }
        assertEquals(order("df register book blood"), "done")
        Using.resource(Program.probe(platform.port, "seller"))(_ => {
          platform.tell("seller", "df register book jade")
          assertEquals(platform.nextContent(), Some("done"))
          body(platform, order)
        })
      })
    })
  }

  /** JADE の DF を、Blood の DF の子にします。 */
  private def adopt(platform: JadePlatform): Unit = {
    val child = service("fipa-df")
    child.setName(home.agent("df"))
    platform.tell(
      DFService.createRequestMessage(
        Agent(),
        net.agent("df"),
        FIPAManagementVocabulary.REGISTER,
        child,
        null
      )
    )
    assertEquals(
      platform.next().map(_.getPerformative),
      Some(ACLMessage.INFORM)
    )
  }

  test("Blood の DF を JADE の DF の子にすると、JADE から深く探せる") {
    withBoth((platform, order) => {
      assertEquals(order(s"df federate df@home ${home.address}"), "done")
      assertEquals(names(platform.searchDf("book")), Set("seller@home"))
      assertEquals(
        names(platform.searchDf("book", depth = 1)),
        Set("seller@home", "blood@net")
      )
    })
  }

  test("JADE の DF を Blood の DF の子にすると、Blood から深く探せて、互いに子でも終わる") {
    withBoth((platform, order) => {
      adopt(platform)
      assertEquals(order("df search book"), "blood:book:blood")
      val both = Set("blood:book:blood", "seller:book:jade")
      assertEquals(order("df around book").split(' ').toSet, both)
      assertEquals(order(s"df federate df@home ${home.address}"), "done")
      assertEquals(order("df around book").split(' ').toSet, both)
      assertEquals(
        names(platform.searchDf("book", depth = 3)),
        Set("seller@home", "blood@net")
      )
    })
  }

  test("iterated-fipa-request で頼むと、JADE の DF と同じように、少しずつ返す") {
    Using.resource(BloodPlatform())(platform => {
      Seq("a", "b", "c").foreach(name => {
        platform.createAgentOn("Main-Container", name, "greeter")
        platform.next()
        val entry = service("book")
        entry.setName(AID(name, AID.ISLOCALNAME))
        platform.tell(
          request(platform, FIPAManagementVocabulary.REGISTER, entry, 1)
        )
        platform.next()
      })
      val ask =
        request(platform, FIPAManagementVocabulary.SEARCH, service("book"), 2)
      ask.setProtocol("iterated-fipa-request")
      ask.setConversationId("batches")
      val answers =
        Seq.fill(2)({
          platform.tell(ask)
          platform.next().getOrElse(fail("返事がありません"))
        })
      assertEquals(
        answers.map(m => DFService.decodeResult(m.getContent).length),
        Seq(2, 1)
      )
      assertEquals(
        answers.map(m =>
          Option(
            m.getUserDefinedParameter(
              "iterated-fipa-request-terminated-session"
            )
          )
        ),
        Seq(None, Some("true"))
      )
    })
  }

  private def request(
      platform: JadeDesk,
      action: String,
      description: DFAgentDescription,
      max: Long
  ): ACLMessage = {
    val constraints = SearchConstraints()
    constraints.setMaxResults(max)
    DFService.createRequestMessage(
      Agent(),
      AID("df", AID.ISLOCALNAME),
      action,
      description,
      constraints
    )
  }
}
