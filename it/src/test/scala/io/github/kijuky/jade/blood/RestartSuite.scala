package io.github.kijuky.jade.blood

import munit.FunSuite

import scala.util.Using

/** メインコンテナーごと BackEnd がなくなったときの動き。 */
class RestartSuite extends FunSuite {

  private def startJade(port: Int): Program =
    Program.asker(port, "blood", "hello")

  test("JADE が落ちて起動し直しても、BackEnd を作り直して登録し直す") {
    val port = JadePlatform.freePort()
    Using.resource(Relay(port))(relay => {
      Using.resource(startJade(port))(first => {
        first.await("asker is ready")
        Using.resource(Program.probe(relay.port, "blood"))(echo => {
          first.await("heard heard:hello from blood")
          // JADE は、AMS を起動する前から BackEnd を作る依頼を受けてしまい、
          // そのときに依頼が届くと起動に失敗するので、起動が済むまで届けない
          relay.block()
          first.crash()
          Using.resource(startJade(port))(second => {
            second.await("asker is ready")
            relay.unblock()
            echo.await("BackEnd is gone")
            echo.await("registering blood again")
            second.await("heard heard:hello from blood")
          })
        })
      })
    })
  }

  test("最初の住所につながらなければ、次の住所の JADE に登録する") {
    val dead = JadePlatform.freePort()
    val port = JadePlatform.freePort()
    Using.resource(startJade(port))(jade => {
      jade.await("asker is ready")
      val other = Map("JADE_OTHER_PORT" -> port.toString)
      Using.resource(Program.probe(dead, "blood", other))(_ => {
        jade.await("heard heard:hello from blood")
      })
    })
  }

  test("つながらないまま時間が過ぎると、あきらめて終わる") {
    val port = JadePlatform.freePort()
    Using.resource(startJade(port))(first => {
      first.await("asker is ready")
      val patience = Map("JADE_MAX_DISCONNECTION_MS" -> "1500")
      Using.resource(Program.probe(port, "blood", patience))(echo => {
        first.crash()
        echo.await("the main container is unreachable")
        assertEquals(echo.exitCode(), Some(1))
      })
    })
  }
}
