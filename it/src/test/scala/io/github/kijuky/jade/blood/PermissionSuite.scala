package io.github.kijuky.jade.blood

import jade.wrapper.StaleProxyException
import munit.FunSuite

import scala.util.Using

/** ポリシーで許されたことだけができます。 */
class PermissionSuite extends FunSuite with GuardTests {
  test("許されないところへは送れず、送り主に通知が届く") {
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

  test("AMS は、頼んだユーザーに許されたことだけをする") {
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
}
