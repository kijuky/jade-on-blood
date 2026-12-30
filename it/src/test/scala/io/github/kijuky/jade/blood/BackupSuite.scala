package io.github.kijuky.jade.blood

import munit.FunSuite

import scala.util.Using

/** メインコンテナーとそのバックアップを、オリジナルの JADE と Blood のどちらでも組み合わせて、順に落とします。 */
class BackupSuite extends FunSuite {

  /** 1 つ目がメインコンテナーで、残りはそのバックアップです。 */
  private enum Main {
    case Blood, Jade

    /** `ports` の `index` 番のポートで動かします。 */
    def start(ports: Seq[Int], index: Int): Program = {
      val port = ports(index)
      this match {
        case Blood =>
          val others = Map("JADE_OTHERS" -> ports.mkString(","))
          Joining.lead(port, s"lead$index", others)
        case Jade if index == 0 =>
          val main = Program.replicated(port)
          main.await("Main-Container@127.0.0.1 is ready")
          main
        case Jade =>
          val backup = Program.backup(port, ports.head, "reader", "hello")
          backup.await("asker is ready")
          backup
      }
    }

    def takeOver: String =
      this match {
        case Blood => "info leading"
        case Jade  => "I'm the new leader"
      }
  }

  private val topics = Map("JADE_TOPICS" -> "1")

  private def withMains(kinds: Seq[Main])(
      body: (Seq[Int], Seq[Program]) => Unit
  ): Unit = {
    val ports = kinds.map(_ => JadePlatform.freePort())
    val started =
      kinds.indices.foldLeft(Seq.empty[Program])((before, index) =>
        before :+ kinds(index).start(ports, index)
      )
    try body(ports, started)
    finally started.foreach(_.close())
  }

  /** `reader` と話し相手が、今のメインコンテナーのもとで、ふつうに動いていることを確かめます。 */
  private def assertWorking(guest: JadeGuest, port: Int, round: Int): Unit = {
    assertEquals(guest.whereIs("reader"), Some("reader-home"))
    assertEquals(guest.agentsOn(guest.name), Set("tester"))
    assert(guest.containers().contains("reader-home"), guest.containers())
    guest.tell("reader", "hi")
    assertEquals(guest.nextContent(), Some("heard:hi"))
    // 購読は、引き継ぐ前のもの
    guest.tellTopic("news", "x")
    assertEquals(guest.nextContent(), Some("heard:x"))
    // 引き継いだあとの購読も、ほかのコンテナーに伝わる
    guest.tell("reader", s"topic subscribe news$round")
    assertEquals(guest.nextContent(), Some("done"))
    guest.tellTopic(s"news$round", "y")
    assertEquals(guest.nextContent(), Some("heard:y"))
    val kind = s"book$round"
    guest.tell("reader", s"df register $kind shop")
    assertEquals(guest.nextContent(), Some("done"))
    assertEquals(
      guest.searchDf(kind).map(_.getName.getLocalName),
      Seq("reader")
    )
    guest.tell("reader", "df deregister")
    assertEquals(guest.nextContent(), Some("done"))
    // あとからも参加できる
    Using.resource(Joining.Full.probe(port, s"late$round"))(_ => {
      guest.tell(s"late$round", "hi")
      assertEquals(guest.nextContent(), Some("heard:hi"))
    })
    guest.awaitGone(s"late$round")
  }

  import Main.*

  Seq(
    Seq(Blood, Blood),
    Seq(Blood, Jade),
    Seq(Jade, Blood),
    Seq(Blood, Blood, Jade),
    Seq(Blood, Jade, Blood),
    Seq(Jade, Blood, Blood),
    Seq(Jade, Jade, Blood)
  ).foreach(kinds => {
    test(s"${kinds.mkString("、")} の順に、代わりを務める") {
      withMains(kinds)((ports, mains) => {
        Using.resource(JadeGuest(ports.head))(guest => {
          val names = topics + ("JADE_CONTAINER" -> "reader-home")
          Using.resource(Joining.Full.probe(ports.head, "reader", names))(_ => {
            guest.tell("reader", "topic subscribe news")
            assertEquals(guest.nextContent(), Some("done"))
            assertWorking(guest, ports.head, 0)
            kinds.indices.tail.foreach(round => {
              mains(round - 1).crash()
              mains(round).await(kinds(round).takeOver)
              // コンテナーに、代わったことが伝わるまで
              Thread.sleep(1500)
              assertWorking(guest, ports(round), round)
            })
          })
        })
      })
    }
  })

  test("止まっている間に代わられたメインコンテナーは、動き出すとバックアップになり、また代わる") {
    withMains(Seq(Blood, Blood))((ports, mains) => {
      val Seq(first, second) = mains: @unchecked
      first.freeze()
      second.await("info leading")
      first.thaw()
      first.await("another main container has taken over")
      first.await("info joined net")
      Using.resource(JadeGuest(ports(1)))(guest => {
        guest.tell("lead0", "hi")
        assertEquals(guest.nextContent(), Some("heard:hi"))
        second.crash()
        first.await("info leading")
        Thread.sleep(1500)
        guest.tell("lead0", "again")
        assertEquals(guest.nextContent(), Some("heard:again"))
        assertEquals(
          guest.containers().toSet,
          Set("Main-Container-2", guest.name)
        )
      })
    })
  }

  test("先に代わるバックアップが止まっていれば、次のバックアップが代わる") {
    withMains(Seq(Blood, Blood, Blood))((ports, mains) => {
      val Seq(first, second, third) = mains: @unchecked
      Using.resource(JadeGuest(ports(0)))(guest => {
        second.crash()
        first.crash()
        third.await("info leading", 40)
        Thread.sleep(1500)
        guest.tell("lead2", "hi")
        assertEquals(guest.nextContent(), Some("heard:hi"))
      })
    })
  }

  test("レジストリを同期しない JADE のバックアップにはなれず、理由を通知して終わる") {
    Using.resource(JadePlatform())(platform => {
      val others = Map("JADE_OTHERS" -> s"${platform.port}")
      Using.resource(
        Joining.startLead(JadePlatform.freePort(), "lead", others)
      )(blood => {
        blood.await("does not accept backups")
        assertEquals(blood.exitCode(), Some(1))
      })
    })
  }
}
