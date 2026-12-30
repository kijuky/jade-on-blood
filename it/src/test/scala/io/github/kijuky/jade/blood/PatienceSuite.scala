package io.github.kijuky.jade.blood

import munit.FunSuite

import java.nio.file.Files
import scala.util.Using

/** 宛先のいないメッセージを残し、宛先が現れたら届けます。 */
class PatienceSuite extends FunSuite {
  private val patient = Map("JADE_PATIENCE_MS" -> "60000")

  /** Blood のメインコンテナーに、宛先のいない `ghost` へ送らせます。 */
  private def sending(more: Map[String, String])(
      body: (JadeGuest, Program) => Unit
  ): Unit = {
    val port = JadePlatform.freePort()
    Using.resource(Joining.lead(port, "blood", more))(lead => {
      Using.resource(JadeGuest(port))(guest => {
        guest.tell("blood", "reach ghost hi")
        body(guest, lead)
      })
    })
  }

  test("宛先が現れると届き、返事も返る") {
    sending(patient)((guest, lead) => {
      lead.await("a message to ghost@net waits")
      Using.resource(Joining.Full.probe(guest.port, "ghost"))(_ => {
        assertEquals(guest.nextContent(), Some("heard:hi"))
      })
    })
  }

  test("期限が来ると、届かなかったことを通知する") {
    sending(Map("JADE_PATIENCE_MS" -> "1500"))((guest, lead) => {
      lead.await("a message to ghost@net waits")
      assert(guest.nextContent().exists(_.contains("MTS-error")))
    })
  }

  test("プロセスが落ちても、残していたものを届ける") {
    val store = Files.createTempDirectory("letters").toString
    val kept = patient + ("JADE_STORE" -> store)
    sending(kept)((guest, first) => {
      first.await("a message to ghost@net waits")
      first.crash()
      Using.resource(Joining.lead(guest.port, "blood", kept))(second => {
        Using.resource(Joining.Full.probe(guest.port, "ghost"))(_ => {
          second.await("the message to ghost@net has arrived")
        })
      })
    })
  }

  test("JADE のコンテナーから預かって、届ける") {
    val port = JadePlatform.freePort()
    val agents = Seq("-agents", s"asker:${classOf[Asker].getName}(ghost,hello)")
    val options = Patient.options(JadeOptions.guest(port), filter = false)
    Using.resource(Joining.lead(port, "blood", patient))(lead => {
      Using.resource(Program.boot(Nil, options ++ agents))(peer => {
        lead.await("a message to ghost@net waits")
        Using.resource(Joining.Full.probe(port, "ghost"))(_ => {
          lead.await("the message to ghost@net has arrived")
          peer.await("heard heard:hello from ghost")
        })
      })
    })
  }

  test("JADE のメインコンテナーに預けて、届けてもらう") {
    val port = JadePlatform.freePort()
    val options = Patient.options(JadeOptions.main(port), filter = true)
    Using.resource(Program.boot(Nil, options))(main => {
      main.await("Main-Container@127.0.0.1 is ready")
      Using.resource(Joining.Full.probe(port, "blood"))(blood => {
        Using.resource(JadeGuest(port))(guest => {
          guest.tell("blood", "reach ghost hi")
          blood.await("waits at Main-Container")
          Using.resource(Joining.Full.probe(port, "ghost"))(_ => {
            assertEquals(guest.nextContent(), Some("heard:hi"))
          })
        })
      })
    })
  }
}
