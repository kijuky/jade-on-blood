package io.github.kijuky.jade.blood

import munit.FunSuite

import scala.util.Using

/** TLS の見本を、TLS で待ち受ける本物の JADE につなぎます。 */
class TlsSuite extends FunSuite with ReconnectTests {
  private val host = "jade.test"

  private def withSecureJade(keys: KeyStore)(
      body: (Int, Program) => Unit
  ): Unit = {
    val port = JadePlatform.freePort()
    Using.resource(Program.secureAsker(port, "blood", "hello", keys))(jade => {
      jade.await("asker is ready")
      body(port, jade)
    })
  }

  private def startEcho(port: Int, name: String, trusted: KeyStore): Program =
    Program.example(
      "echo_tls",
      port,
      "blood",
      name,
      trusted.certificate.toString
    )

  test("つないで、メッセージを往復させる") {
    val keys = KeyStore(host)
    withSecureJade(keys)((port, jade) => {
      Using.resource(startEcho(port, host, keys))(echo => {
        echo.await("registered blood@")
        jade.await("heard echo:hello from blood")
      })
    })
  }

  test("証明書を信用できなければ、つながない") {
    withSecureJade(KeyStore(host))((port, _) => {
      Using.resource(startEcho(port, host, KeyStore(host)))(echo => {
        echo.await("UnknownIssuer")
        assertEquals(echo.exitCode(), Some(1))
      })
    })
  }

  test("証明書の名前が違えば、つながない") {
    val keys = KeyStore(host)
    withSecureJade(keys)((port, _) => {
      Using.resource(startEcho(port, "other.test", keys))(echo => {
        echo.await("NameMismatch")
        assertEquals(echo.exitCode(), Some(1))
      })
    })
  }

  override protected def prefix: String = "echo"

  override protected def withAgent(
      body: (JadePlatform, Proxy) => Unit
  ): Unit = {
    val keys = KeyStore(host)
    Using.resource(JadePlatform(Some(keys)))(platform => {
      Using.resource(SealedRelay(platform.port))(relay => {
        Using.resource(startEcho(relay.port, host, keys))(echo => {
          echo.await("registered blood@")
          platform.tell("blood", "ready")
          assertEquals(platform.nextContent(), Some("echo:ready"))
          body(platform, relay)
        })
      })
    })
  }

  Side.values.foreach(side => {
    test(s"$side で返事だけがなくなっても、つなぎ直して 1 回だけ届く") {
      withAgent((platform, relay) => {
        relay.loseNextResponse(side)
        assertOnce(platform, "once")
      })
    }
  })

  /** JADE を落とし、`renewed` の鍵で起動し直します。 */
  private def withRestart(keys: KeyStore, renewed: KeyStore)(
      body: Program => Unit
  ): Unit = {
    val port = JadePlatform.freePort()
    Using.resource(SealedRelay(port))(relay => {
      Using.resource(Program.secureAsker(port, "blood", "hello", keys))(
        first => {
          first.await("asker is ready")
          Using.resource(startEcho(relay.port, host, keys))(_ => {
            first.await("heard echo:hello from blood")
            relay.block()
            first.crash()
            Using.resource(
              Program.secureAsker(port, "blood", "hello", renewed)
            )(second => {
              second.await("asker is ready")
              relay.unblock()
              body(second)
            })
          })
        }
      )
    })
  }

  test("JADE が起動し直しても、つなぎ直して登録し直す") {
    val keys = KeyStore(host)
    withRestart(keys, keys)(_.await("heard echo:hello from blood", 30))
  }

  test("起動し直した JADE の証明書を信用できなければ、つなぎ直さない") {
    withRestart(KeyStore(host), KeyStore(host))(second => {
      // 断ったわけは、JADE にも伝わる
      second.await("unknown_ca", 30)
      intercept[AssertionError](second.await("heard echo:hello", 5))
    })
  }
}
