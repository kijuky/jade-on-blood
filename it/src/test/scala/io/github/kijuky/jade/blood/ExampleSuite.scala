package io.github.kijuky.jade.blood

import munit.FunSuite

import scala.util.Using

/** 見本の実行ファイルを、平文と TLS でつなぎます。 */
class ExampleSuite extends FunSuite {
  private val host = "jade.test"

  test("平文でつなぐ") {
    Using.resource(JadePlatform())(platform => {
      Using.resource(Program.example("echo_tcp", platform.port, "blood"))(
        echo => {
          echo.await("registered blood@")
          platform.tell("blood", "hello")
          assertEquals(platform.nextContent(), Some("echo:hello"))
          platform.tell("blood", "stop")
          assertEquals(echo.exitCode(), Some(0))
        }
      )
    })
  }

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

  test("TLS でつなぐ") {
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
}
