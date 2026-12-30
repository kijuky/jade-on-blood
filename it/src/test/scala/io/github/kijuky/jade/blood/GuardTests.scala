package io.github.kijuky.jade.blood

import jade.lang.acl.ACLMessage
import munit.FunSuite

import scala.util.Using

/** ユーザーを確かめる Blood のメインコンテナー（JADE-S）を使うテスト。 */
trait GuardTests { this: FunSuite =>
  protected val alice = "alice:right"
  protected val bob = "bob:also right"

  protected val lead =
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

  protected def withMain(body: (Int, Program) => Unit): Unit = {
    val port = JadePlatform.freePort()
    Using.resource(Joining.lead(port, "blood", lead))(body(port, _))
  }

  protected def as(
      owner: String,
      more: (String, String)*
  ): Map[String, String] =
    Map("JADE_OWNER" -> owner) ++ more

  /** AMS の、次の返事です。 */
  protected def verdict(guest: JadeGuest): (Int, String) = {
    val reply = guest.next().getOrElse(fail("返事がありません"))
    assertEquals(reply.getSender.getLocalName, "ams")
    (reply.getPerformative, reply.getContent)
  }

  protected def assertDenied(guest: JadeGuest): Unit = {
    val (performative, content) = verdict(guest)
    assertEquals(performative, ACLMessage.REFUSE)
    assert(content.contains("unauthorised"), content)
  }

  protected def assertDone(guest: JadeGuest): Unit =
    assertEquals(verdict(guest)._1, ACLMessage.INFORM)
}
