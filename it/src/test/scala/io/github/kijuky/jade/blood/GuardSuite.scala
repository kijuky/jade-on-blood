package io.github.kijuky.jade.blood

import jade.wrapper.StaleProxyException
import munit.FunSuite

import scala.util.Using

/** ユーザーを確かめる Blood のメインコンテナー（JADE-S）に、オリジナルの JADE と、Blood のコンテナーが参加します。 */
class GuardSuite extends FunSuite with GuardTests {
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
      // 認証は通るが、コンテナーを作ってはいけないユーザー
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

  test("所有者のパスワードが違えば、メインコンテナーは始まらない") {
    val broken = lead + ("JADE_OWNER" -> "root:wrong")
    Using.resource(
      Joining.startLead(JadePlatform.freePort(), "blood", broken)
    )(blood => {
      blood.await("root cannot create the platform")
      assertEquals(blood.exitCode(), Some(1))
    })
  }

  test("ユーザーを名乗った JADE の分割コンテナーも参加する") {
    val asker = s"asker:${classOf[Asker].getName}(blood,hello)"
    withMain((port, _) => {
      Using.resource(Program.micro(port, asker, Some(alice)))(
        _.await("heard heard:hello from blood")
      )
      Using.resource(Program.micro(port, asker, Some("alice:wrong")))(jade => {
        intercept[AssertionError](jade.await("heard", 3))
      })
    })
  }

  test("バックアップが代わっても、同じように確かめる") {
    val ports = Seq.fill(2)(JadePlatform.freePort())
    def start(i: Int, name: String) =
      Joining.lead(
        ports(i),
        name,
        lead + ("JADE_OTHERS" -> ports(1 - i).toString)
      )
    Using.resource(start(0, "blood"))(first => {
      Using.resource(start(1, "backup"))(second => {
        Using.resource(JadeGuest(ports.head, Some(bob)))(guest => {
          first.crash()
          second.await("leading net")
          guest.killAgent("backup")
          assertDenied(guest)
          assertEquals(guest.ownerOf("backup"), Some("root"))
          guest.host("bob-1", jade.core.Agent())
          intercept[StaleProxyException] {
            guest.host("eve", jade.core.Agent())
          }
          Using.resource(Joining.Full.startProbe(ports.last, "x"))(
            _.await("JADESecurityException")
          )
        })
      })
    })
  }
}
