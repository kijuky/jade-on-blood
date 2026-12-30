package io.github.kijuky.jade.blood

import jade.imtp.leap.JICP.JICPProtocol
import jade.lang.acl.ACLMessage
import munit.FunSuite

import scala.util.Using

/** Blood で書いたコンテナーに、JADE と Blood の分割コンテナーがつなぎます。 */
class SplitSuite extends FunSuite with ReconnectTests {

  /** Blood のメインコンテナーに、中継を通して、Blood の分割コンテナーをつなぎます。 */
  private def withSplit(environment: (String, String)*)(
      body: (BloodPlatform, Relay, Program) => Unit
  ): Unit =
    Using.resource(BloodPlatform(Joining.Split))(platform => {
      Using.resource(Relay(platform.port))(relay => {
        Using.resource(Program.probe(relay.port, "blood", environment.toMap))(
          blood => {
            platform.tell("blood", "ready")
            assertEquals(platform.nextContent(), Some("heard:ready"))
            body(platform, relay, blood)
          }
        )
      })
    })

  override protected def prefix: String = "heard"

  override protected def withAgent(body: (JadeDesk, Proxy) => Unit): Unit =
    withSplit()((platform, relay, _) => {
      body(platform, relay)
    })

  Seq("lead" -> "メインコンテナー", "blood" -> "ほかの分割コンテナー").foreach((name, place) => {
    test(s"JADE の分割コンテナーがつなぎ、${place}のエージェントとやり取りする") {
      withSplit()((platform, _, _) => {
        Using.resource(Program.micro(platform.port, name, "hello"))(micro => {
          micro.await(s"heard heard:hello from $name")
          platform.tell("asker", "hi")
          micro.await("heard hi from tester")
          assertEquals(
            platform.whereIs("asker"),
            Some(s"BE-127.0.0.1_${platform.port}-2")
          )
        })
      })
    }
  })

  test("送ったあとに返事だけがなくなっても、相手には 1 回だけ届く") {
    withSplit()((platform, relay, _) => {
      relay.loseNextResponse(Side.Out)
      assertOnce(platform, "once")
    })
  }

  test("受けたあとに返事だけがなくなっても、エージェントは 1 回だけ受け取る") {
    withSplit()((platform, relay, blood) => {
      relay.loseNextResponse(Side.Inp)
      assertOnce(platform, "once")
      blood.await("duplicated command")
    })
  }

  test("切れている間のメッセージは、つなぎ直すと、順番に届く") {
    withSplit()((platform, relay, _) => {
      relay.block()
      relay.cut(Side.values*)
      Thread.sleep(300)
      val contents = (1 to 50).map(n => s"m$n")
      contents.foreach(platform.tell("blood", _))
      Thread.sleep(500)
      relay.unblock()
      val answers = contents.map(_ => platform.nextContent())
      assertEquals(answers.flatten, contents.map("heard:" + _))
    })
  }

  test("何も流れなければ休み、送るものがあれば、つなぎ直してから受け取る") {
    withSplit("JADE_DROP_DOWN_MS" -> "500")((platform, relay, blood) => {
      platform.tell("blood", "nap 2000")
      blood.await("connection dropped")
      assert(relay.passed.exists(_.kind == JICPProtocol.DROP_DOWN_TYPE))
      platform.tell("blood", "hello")
      assertEquals(platform.nextContent(), Some("heard:hello"))
    })
  }

  test("戻らないまま時間が過ぎると、名前が空き、遅れて戻れば登録し直す") {
    withSplit("JADE_MAX_DISCONNECTION_MS" -> "1500")(
      (platform, relay, blood) => {
        // Blood の FrontEnd は、同じ時間であきらめる前に、作り直しを頼む
        blood.freeze()
        relay.cut(Side.values*)
        platform.lead.await("the FrontEnd has not come back")
        platform.awaitGone("blood")
        platform.tell("blood", "lost")
        assertEquals(
          platform.next().map(_.getPerformative),
          Some(ACLMessage.FAILURE)
        )
        blood.thaw()
        blood.await("registering blood again")
        Iterator.continually(platform.stateOf("blood")).find(_.nonEmpty)
        platform.tell("blood", "hello")
        assertEquals(platform.nextContent(), Some("heard:hello"))
      }
    )
  }

  test("AMS から終わらせると、FrontEnd も終わる") {
    withSplit()((platform, _, blood) => {
      Using.resource(Program.micro(platform.port, "blood", "hello"))(micro => {
        micro.await("heard heard:hello from blood")
        platform.killMember()
        assertEquals(
          platform.next().map(_.getPerformative),
          Some(ACLMessage.INFORM)
        )
        assert(blood.exitCode().nonEmpty)
        platform.awaitGone("blood")
        platform
          .containers()
          .filter(_.startsWith("BE-"))
          .foreach(platform.killContainer)
        assert(micro.exitCode().nonEmpty)
      })
    })
  }

  test("メインコンテナーが起動し直すと、分割コンテナーは作り直しを頼む") {
    val port = JadePlatform.freePort()
    Using.resource(Joining.lead(port, "lead"))(first => {
      Using.resource(Program.micro(port, "blood", "hello"))(micro => {
        Using.resource(Program.probe(port, "blood"))(blood => {
          micro.await("heard heard:hello from blood")
          first.crash()
          Using.resource(Joining.lead(port, "lead"))(_ => {
            blood.await("registering blood again")
            Using.resource(JadeGuest(port))(guest => {
              guest.tell("blood", "hi")
              assertEquals(guest.nextContent(), Some("heard:hi"))
              Iterator.continually(guest.stateOf("asker")).find(_.nonEmpty)
              guest.tell("asker", "back")
              micro.await("heard back from tester", seconds = 60)
            })
          })
        })
      })
    })
  }

  test("JADE に参加した Blood の通常のコンテナーにもつなげ、そのコンテナーが参加し直すと、一緒に登録し直す") {
    val port = JadePlatform.freePort()
    val door = JadePlatform.freePort()
    val host =
      Map("JADE_LISTEN" -> door.toString, "JADE_KEEP_ALIVE_MS" -> "500")
    Using.resource(Program.asker(port, "blood", "hello"))(first => {
      first.await("asker is ready")
      Using.resource(Program.probe(port, "host", host))(member => {
        Using.resource(Program.probe(door, "blood"))(_ => {
          first.await("heard heard:hello from blood")
          first.crash()
          member.await("no main container")
          Using.resource(Program.asker(port, "blood", "hi"))(second => {
            member.await("joined again", seconds = 60)
            second.await("heard heard:hi from blood")
          })
        })
      })
    })
  }

  test("同じ分割コンテナーの中のメッセージは、重ねて配らない") {
    Using.resource(BloodPlatform(Joining.Split))(platform => {
      val asker = classOf[Asker].getName
      val agents = s"a:$asker(b,ping);b:$asker(a,pong)"
      Using.resource(Program.micro(platform.port, agents))(micro => {
        micro.await("heard pong from b")
        // 0.5 秒ごとに送る
        Thread.sleep(5000)
        val heard = micro.output.count(_.contains("heard pong from b"))
        assert(5 <= heard && heard <= 14, s"$heard 回")
      })
    })
  }

  test("つないでいるコンテナーが終わると、分割コンテナーも終わる") {
    val door = JadePlatform.freePort()
    Using.resource(BloodPlatform())(platform => {
      val host = Map("JADE_LISTEN" -> door.toString)
      Using.resource(Program.probe(platform.port, "host", host))(member => {
        Using.resource(Program.probe(door, "blood"))(blood => {
          platform.tell("blood", "hi")
          assertEquals(platform.nextContent(), Some("heard:hi"))
          platform.killMember()
          assert(blood.exitCode().nonEmpty)
          assert(member.exitCode().nonEmpty)
          assert(!platform.containers().exists(_.startsWith("BE-")))
        })
      })
    })
  }

  test("バックアップのメインコンテナーにつないでいれば、代わったあとも続く") {
    val ports = Seq.fill(2)(JadePlatform.freePort())
    val others = Map("JADE_OTHERS" -> ports.mkString(","))
    Using.resource(Joining.lead(ports.head, "lead0", others))(first => {
      Using.resource(Joining.lead(ports.last, "lead1", others))(second => {
        Using.resource(Program.probe(ports.last, "blood"))(_ => {
          first.crash()
          second.await("info leading")
          Using.resource(JadeGuest(ports.last))(guest => {
            guest.tell("blood", "hi")
            assertEquals(guest.nextContent(), Some("heard:hi"))
          })
        })
      })
    })
  }
}
