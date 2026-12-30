package io.github.kijuky.jade.blood

import jade.lang.acl.ACLMessage
import jade.wrapper.StaleProxyException
import munit.FunSuite

import scala.util.Using

/** 利用者を確かめる Blood のメインコンテナー（JADE-S）に、本物の JADE と、Blood のコンテナーが参加します。 */
class GuardSuite extends FunSuite {
  private val alice = "alice:right"
  private val bob = "bob:also right"

  private val lead =
    Map(
      "JADE_OWNER" -> "root:secret",
      "JADE_USERS" -> "root secret\nalice right\nbob also right\ncarol fine\n",
      "JADE_POLICY" ->
        """grant principal jade.security.Name "root" {
          |  permission jade.security.MessagePermission "", "send-to";
          |  permission jade.security.AMSPermission "", "register";
          |  permission jade.security.AgentPermission "", "create";
          |  permission jade.security.PlatformPermission "", "create";
          |  permission jade.security.ContainerPermission "", "create";
          |};
          |grant principal jade.security.Name "alice" {
          |  permission jade.security.ContainerPermission "container-owner=alice", "create";
          |  permission jade.security.AMSPermission "", "register,modify";
          |  permission jade.security.MessagePermission "", "send-to";
          |  permission jade.security.AgentPermission "", "create,suspend,resume";
          |  permission jade.security.PlatformPermission "", "kill";
          |};
          |// 自分のものだけを動かし、root のエージェントには送れない
          |grant principal jade.security.Name "bob" {
          |  permission jade.security.ContainerPermission "container-owner=bob", "create";
          |  permission jade.security.AgentPermission "agent-owner=bob,agent-name=tester@*,agent-name=bob-*", "create,kill";
          |  permission jade.security.AMSPermission "agent-name=tester@*,agent-name=bob-*", "register";
          |  permission jade.security.MessagePermission "agent-owner=bob,agent-name=ams@*,agent-name=df@*", "send-to";
          |  permission jade.security.MessagePermission "agent-owner=alice", "send-to";
          |};
          |""".stripMargin
    )

  private def withMain(body: (Int, Program) => Unit): Unit = {
    val port = JadePlatform.freePort()
    Using.resource(Joining.lead(port, "blood", lead))(body(port, _))
  }

  private def as(owner: String, more: (String, String)*): Map[String, String] =
    Map("JADE_OWNER" -> owner) ++ more

  /** AMS の、次の返事です。 */
  private def verdict(guest: JadeGuest): (Int, String) = {
    val reply = guest.next().getOrElse(fail("返事がありません"))
    assertEquals(reply.getSender.getLocalName, "ams")
    (reply.getPerformative, reply.getContent)
  }

  private def assertDenied(guest: JadeGuest): Unit = {
    val (performative, content) = verdict(guest)
    assertEquals(performative, ACLMessage.REFUSE)
    assert(content.contains("unauthorised"), content)
  }

  private def assertDone(guest: JadeGuest): Unit =
    assertEquals(verdict(guest)._1, ACLMessage.INFORM)

  test("名乗らないコンテナーと、パスワードの違うコンテナーは、参加できない") {
    withMain((port, blood) => {
      Using.resource(Program.peer(port, "blood", "hi"))(jade => {
        jade.await("JADESecurityException")
      })
      Seq(Joining.Full, Joining.Split).foreach(joining => {
        Seq("alice:wrong", "nobody:right", "alice:", "").foreach(owner => {
          Using.resource(joining.startProbe(port, "x", as(owner)))(guest => {
            assertEquals(guest.exitCode(), Some(1))
          })
        })
      })
      // 認証は通るが、コンテナーを作ってはいけない利用者
      Using.resource(Joining.Full.startProbe(port, "x", as("carol:fine")))(
        _.await("JADESecurityException")
      )
      assert(!blood.output.exists(_.contains("wrong")))
    })
  }

  test("名乗った JADE と Blood のコンテナーが参加し、やり取りする") {
    withMain((port, _) => {
      Using.resource(JadeGuest(port, Some(alice)))(guest => {
        guest.tell("blood", "hi")
        assertEquals(guest.nextContent(), Some("heard:hi"))
        Seq(Joining.Full, Joining.Split).foreach(joining => {
          Using.resource(joining.probe(port, s"bob-$joining", as(bob)))(_ => {
            guest.tell(s"bob-$joining", "hi")
            assertEquals(guest.nextContent(), Some("heard:hi"))
          })
        })
      })
    })
  }

  test("許されないところへは送れず、送り主に知らせが届く") {
    withMain((port, _) => {
      Using.resource(JadeGuest(port, Some(alice)))(guest => {
        Seq(Joining.Full, Joining.Split).foreach(joining => {
          Using.resource(joining.probe(port, s"bob-$joining", as(bob)))(_ => {
            guest.tell(s"bob-$joining", "reach blood hi")
            val answer = guest.nextContent()
            assert(answer.exists(_.contains("Not authorised")), answer)
          })
        })
      })
    })
  }

  test("許されない名前のエージェントは、動かせない") {
    withMain((port, _) => {
      Using.resource(Joining.Full.startProbe(port, "eve", as(bob)))(guest => {
        guest.await("eve may not run")
      })
      Using.resource(JadeGuest(port, Some(bob)))(guest => {
        intercept[StaleProxyException] {
          guest.host("eve", jade.core.Agent())
        }
        guest.host("bob-2", jade.core.Agent())
      })
    })
  }

  test("AMS は、頼んだ利用者に許されたことだけをする") {
    withMain((port, blood) => {
      Using.resource(JadeGuest(port, Some(bob)))(guest => {
        guest.killAgent("blood")
        assertDenied(guest)
        guest.setState("blood", "suspended")
        assertDenied(guest)
        guest.killContainer("Main-Container")
        assertDenied(guest)
        guest.shutdown()
        assertDenied(guest)
        guest.list("far@away", on = true)
        assertDenied(guest)
        guest.moveAgent("blood", guest.name)
        assertDenied(guest)
        guest.createAgentOn("Main-Container", "bob-3", "greeter")
        assertDone(guest)
        guest.createAgentOn("Main-Container", "eve", "greeter")
        assertDenied(guest)
        // 頼んで作ったものは、頼んだ人のもの
        assertEquals(guest.ownerOf("bob-3"), Some("bob"))
        assertEquals(guest.ownerOf("blood"), Some("root"))
        assertEquals(guest.whereIs("bob-3"), Some("Main-Container"))
        guest.killAgent("bob-3")
        assertDone(guest)
      })
      Using.resource(JadeGuest(port, Some(alice)))(guest => {
        guest.setState("blood", "suspended")
        assertDone(guest)
        guest.setState("blood", "active")
        assertDone(guest)
        guest.shutdown()
        assert(blood.exitCode().nonEmpty)
      })
    })
  }

  test("コンテナーだけの決まりでも、確かめる") {
    val own =
      """grant principal jade.security.Name "*" {
        |  permission jade.security.AgentPermission "agent-name=yes-*", "create";
        |  permission jade.security.MessagePermission "agent-name=tester@*,agent-name=ams@*", "send-to";
        |};""".stripMargin
    withMain((port, _) => {
      Using.resource(JadeGuest(port, Some(alice)))(guest => {
        val environment = as(alice, "JADE_OWN_POLICY" -> own)
        Using.resource(Joining.Full.probe(port, "member", environment))(_ => {
          guest.createAgent("no-1", "greeter")
          assertDenied(guest)
          guest.createAgent("yes-1", "greeter")
          assertDone(guest)
          guest.tell("member", "reach blood hi")
          assert(guest.nextContent().exists(_.contains("Not authorised")))
        })
      })
    })
  }

  test("持ち主のパスワードが違えば、メインコンテナーは始まらない") {
    val broken = lead + ("JADE_OWNER" -> "root:wrong")
    Using.resource(
      Joining.startLead(JadePlatform.freePort(), "blood", broken)
    )(blood => {
      blood.await("root cannot create the platform")
      assertEquals(blood.exitCode(), Some(1))
    })
  }
}
