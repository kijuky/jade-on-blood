package io.github.kijuky.jade.blood

import munit.FunSuite

import scala.util.Using

/** TLS のサンプルを、TLS で待ち受けるオリジナルの JADE につなぐ、証明書を見せるかどうかによらないテスト。 */
trait TlsTests extends ReconnectTests { this: FunSuite =>
  protected val host: String = "jade.test"

  /** FrontEnd が見せる証明書です。 */
  protected def visitor: Option[KeyStore]

  private def newKeys(): KeyStore = KeyStore(host, visitor)

  protected def withSecureJade(keys: KeyStore)(
      body: (Int, Program) => Unit
  ): Unit = {
    val port = JadePlatform.freePort()
    Using.resource(Program.secureAsker(port, "blood", "hello", keys))(jade => {
      jade.await("asker is ready")
      body(port, jade)
    })
  }

  protected def startEcho(
      port: Int,
      name: String,
      trusted: KeyStore,
      shown: Seq[String] = shownBy(visitor, visitor)
  ): Program =
    Program.example(
      "echo_tls",
      port,
      "blood",
      name +: trusted.certificate.toString +: shown*
    )

  /** 証明書とその鍵の、サンプルへの引数です。 */
  protected def shownBy(
      certificate: Option[KeyStore],
      key: Option[KeyStore]
  ): Seq[String] =
    (certificate.map(_.certificate) ++ key.map(_.key)).map(_.toString).toSeq

  test("つないで、メッセージを往復させる") {
    val keys = newKeys()
    withSecureJade(keys)((port, jade) => {
      Using.resource(startEcho(port, host, keys))(echo => {
        echo.await("registered blood@")
        jade.await("heard echo:hello from blood")
      })
    })
  }

  test("証明書を信用できなければ、つながない") {
    withSecureJade(newKeys())((port, _) => {
      Using.resource(startEcho(port, host, newKeys()))(echo => {
        echo.await("UnknownIssuer")
        assertEquals(echo.exitCode(), Some(1))
      })
    })
  }

  test("証明書の名前が違えば、つながない") {
    val keys = newKeys()
    withSecureJade(keys)((port, _) => {
      Using.resource(startEcho(port, "other.test", keys))(echo => {
        echo.await("NameMismatch")
        assertEquals(echo.exitCode(), Some(1))
      })
    })
  }

  override protected def prefix: String = "echo"

  private def door(platform: JadePlatform): Int =
    if (visitor.isEmpty) platform.port else platform.restfulPort

  override protected def withAgent(
      body: (JadeDesk, Proxy) => Unit
  ): Unit = {
    val keys = newKeys()
    Using.resource(JadePlatform(Some(keys)))(platform => {
      Using.resource(SealedRelay(door(platform)))(relay => {
        Using.resource(startEcho(relay.port, host, keys))(echo => {
          echo.await("registered blood@")
          platform.tell("blood", "ready")
          assertEquals(platform.nextContent(), Some("echo:ready"))
          body(platform, relay)
        })
      })
    })
  }

  // TLS の 1 つの記録には、16 KB までしか入らない
  test("1 つの記録に収まらないメッセージも、往復させる") {
    withAgent((platform, _) => assertOnce(platform, "0123456789" * 20_000))
  }

  Side.values.foreach(side => {
    test(s"$side で返事だけがなくなっても、再接続して 1 回だけ届く") {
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

  test("JADE が起動し直しても、再接続して登録し直す") {
    val keys = newKeys()
    withRestart(keys, keys)(_.await("heard echo:hello from blood", 30))
  }

  test("起動し直した JADE の証明書を信用できなければ、再接続しない") {
    withRestart(newKeys(), newKeys())(second => {
      // JADE には unknown_ca が伝わる。JADE がまだ送っている途中なら、接続が切れたことだけが伝わる
      second.await("reading incoming packet from", 25)
      intercept[AssertionError](second.await("heard echo:hello", 5))
    })
  }
}
