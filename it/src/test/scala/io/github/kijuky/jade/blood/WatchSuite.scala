package io.github.kijuky.jade.blood

import jade.content.AgentAction
import jade.core.AID
import jade.domain.JADEAgentManagement.DebugOff
import jade.domain.JADEAgentManagement.DebugOn
import jade.domain.JADEAgentManagement.SniffOff
import jade.domain.JADEAgentManagement.SniffOn
import jade.domain.FIPAAgentManagement.AMSAgentDescription
import jade.lang.acl.ACLMessage
import munit.FunSuite

import scala.util.Using

/** Blood のメインコンテナーに、JADE の監視ツールをつなぎます。 */
class WatchSuite extends FunSuite {
  private def id(name: String) = AID(name, AID.ISLOCALNAME)

  private def withWatcher(platform: JadeDesk, subscribes: Boolean)(
      body: Watcher => Unit
  ): Unit = {
    val watcher = Watcher(subscribes)
    platform.host("watcher", watcher)
    body(watcher)
  }

  private def ask(platform: JadeDesk, action: AgentAction): Unit = {
    platform.askAms(action)
    assertEquals(
      platform.next().map(_.getPerformative),
      Some(ACLMessage.INFORM)
    )
  }

  private def sniffOn(name: String): SniffOn = {
    val action = SniffOn()
    action.setSniffer(id("watcher"))
    action.addSniffedAgents(id(name))
    action
  }

  private def debugOn(name: String): DebugOn = {
    val action = DebugOn()
    action.setDebugger(id("watcher"))
    action.addDebuggedAgents(id(name))
    action
  }

  test("RMA のように購読すると、今の姿に続けて、起きたことが順に届く") {
    Using.resource(BloodPlatform())(platform => {
      withWatcher(platform, subscribes = true)(watcher => {
        val before = watcher.await("platform-description")
        assertEquals(before.head, "meta_reset-events")
        Seq(
          "added-container Main-Container",
          "added-container Container-1",
          "born-agent ams@net Main-Container active",
          "born-agent lead@net Main-Container active",
          "born-agent watcher@net Container-1 active",
          "platform-description net"
        ).foreach(text => assert(before.contains(text), before))

        Using.resource(Joining.Full.probe(platform.port, "blood"))(_ => {
          watcher.await("added-container Container-2")
          watcher.await("born-agent blood@net Container-2 active")
          platform.setState("blood", AMSAgentDescription.SUSPENDED)
          watcher.await("suspended-agent blood Container-2")
          platform.setState("blood", AMSAgentDescription.ACTIVE)
          watcher.await("resumed-agent blood Container-2")
          platform.killMember()
          watcher.await("kill-container-requested Container-2")
          watcher.await("dead-agent blood Container-2")
          watcher.await("removed-container Container-2")
        })
      })
    })
  }

  test("JADE のエージェントが移ると、元と先が届く") {
    Using.resource(BloodPlatform())(platform => {
      Using.resource(Program.peer(platform.port, "lead", "hello"))(peer => {
        peer.await("asker is ready")
        withWatcher(platform, subscribes = true)(watcher => {
          watcher.await("platform-description")
          platform.moveAgent("asker", "Container-1")
          watcher.await("moved-agent asker Container-2 Container-1")
        })
      })
    })
  }

  Seq(
    "メインコンテナー" -> Option.empty[Joining],
    "通常のコンテナー" -> Some(Joining.Full),
    "分割コンテナー" -> Some(Joining.Split)
  ).foreach((place, joining) => {
    test(s"Sniffer のように、${place}のエージェントの送受信を見て、やめると届かなくなる") {
      Using.resource(BloodPlatform(joining.getOrElse(Joining.Full)))(
        platform => {
          val name = if (joining.isEmpty) "lead" else "blood"
          val program = joining.map(_.probe(platform.port, "blood"))
          try
            withWatcher(platform, subscribes = false)(watcher => {
              ask(platform, sniffOn(name))
              assertEquals(watcher.await("started"), Seq("started"))
              platform.tell(name, "hi")
              assertEquals(
                watcher.await("sent-message"),
                Seq(
                  s"posted-message tester $name \"hi\"",
                  s"sent-message $name tester \"heard:hi\""
                )
              )
              assertEquals(platform.nextContent(), Some("heard:hi"))
              val off = SniffOff()
              off.setSniffer(id("watcher"))
              off.addSniffedAgents(id(name))
              ask(platform, off)
              platform.tell(name, "hi")
              assertEquals(platform.nextContent(), Some("heard:hi"))
              assert(watcher.isQuiet)
            })
          finally program.foreach(_.close())
        }
      )
    }
  })

  test("Introspector のように、受け取ったことと、状態の変化も見る") {
    Using.resource(BloodPlatform())(platform => {
      Using.resource(Joining.Full.probe(platform.port, "blood"))(_ => {
        withWatcher(platform, subscribes = false)(watcher => {
          ask(platform, debugOn("blood"))
          watcher.await("changed-agent-state blood Active Active")
          platform.setState("blood", AMSAgentDescription.SUSPENDED)
          watcher.await("changed-agent-state blood Active Suspended")
          platform.next()
          platform.tell("blood", "hi")
          watcher.await("posted-message tester blood")
          assert(watcher.isQuiet)
          platform.setState("blood", AMSAgentDescription.ACTIVE)
          platform.next()
          watcher.await("received-message tester blood")
          watcher.await("sent-message blood tester")
          val off = DebugOff()
          off.setDebugger(id("watcher"))
          off.addDebuggedAgents(id("blood"))
          ask(platform, off)
        })
      })
    })
  }

  test("JADE のメインコンテナーのツールも、参加した Blood のエージェントを見る") {
    Using.resource(JadePlatform(joining = Joining.Full))(platform => {
      Using.resource(Joining.Full.probe(platform.port, "blood"))(_ => {
        withWatcher(platform, subscribes = false)(watcher => {
          ask(platform, sniffOn("blood"))
          watcher.await("started")
          platform.tell("blood", "hi")
          watcher.await("sent-message blood tester")
          assertEquals(platform.nextContent(), Some("heard:hi"))
        })
      })
    })
  }
}
