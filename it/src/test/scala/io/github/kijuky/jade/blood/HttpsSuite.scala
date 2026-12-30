package io.github.kijuky.jade.blood

import jade.lang.acl.ACLMessage
import munit.FunSuite

import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509ExtendedTrustManager
import java.net.Socket
import java.security.cert.X509Certificate
import javax.net.ssl.SSLEngine
import scala.util.Using

/** HTTPS の MTP で、ほかのプラットフォームのオリジナルの JADE とやり取りします。
  *
  * JADE は、一度 HTTPS の MTP を開けると、同じ JVM では HTTP の MTP を開けられなくなるので、相手は別の JVM で動かします。
  */
class HttpsSuite extends FunSuite {
  private val net = KeyStore("localhost")

  /** Blood のメインコンテナーと、`away` の JADE に参加した話し相手を用意します。 */
  private def withBoth(away: KeyStore, trusted: KeyStore, only: Boolean)(
      body: (Outside, JadeGuest, Program) => Unit
  ): Unit = {
    val home = Outside("net", keys = Some(net))
    val environment =
      Map(
        "JADE_HTTP" -> home.port.toString,
        "JADE_HTTP_HOST" -> "localhost",
        "JADE_HTTPS_OWN" -> net.certificate.toString,
        "JADE_HTTPS_KEY" -> net.key.toString,
        "JADE_HTTPS_TRUSTED" -> trusted.certificate.toString
      ) ++ Option.when(only)("JADE_HTTPS_ONLY" -> "yes")
    val port = JadePlatform.freePort()
    Using.resource(
      Joining.lead(JadePlatform.freePort(), "blood", environment)
    )(lead => {
      Using.resource(
        Program.platform(port, Outside("away", keys = Some(away)))
      )(_ => {
        Using.resource(JadeGuest(port))(body(home, _, lead))
      })
    })
  }

  private def ask(guest: JadeGuest, home: Outside, content: String): Unit = {
    val message = ACLMessage(ACLMessage.REQUEST)
    message.addReceiver(home.agent("blood"))
    message.setContent(content)
    guest.tell(message)
  }

  test("JADE と、両方向でやり取りする") {
    val away = KeyStore("localhost")
    withBoth(away, trusted = away, only = false)((home, guest, _) => {
      ask(guest, home, "hi")
      assertEquals(guest.nextContent(), Some("heard:hi"))
      val content = "x" * 100000
      ask(guest, home, content)
      assertEquals(guest.nextContent(), Some(s"heard:$content"))
    })
  }

  test("互いに証明書を求めてもやり取りし、見せない相手は拒否する") {
    val away = KeyStore("localhost", visitor = Some(net))
    withBoth(away, trusted = away, only = true)((home, guest, _) => {
      ask(guest, home, "kanji")
      assertEquals(guest.nextContent(), Some("日本語😀"))
      Using.resource(stranger(home.port))(socket => {
        intercept[SSLException]({
          // TLS 1.3 では、拒否されたことは、次に読むときに分かる
          socket.startHandshake()
          socket.getInputStream.read()
        })
      })
      ask(guest, home, "hi")
      assertEquals(guest.nextContent(), Some("heard:hi"))
    })
  }

  test("信用していない証明書の相手には、送らない") {
    val away = KeyStore("localhost")
    withBoth(away, trusted = net, only = false)((home, guest, lead) => {
      ask(guest, home, "hi")
      assertEquals(guest.nextContent(3), None)
      lead.await("UnknownIssuer")
    })
  }

  /** 証明書を見せず、相手のものも確かめずにつなぐ、よその人です。 */
  private def stranger(port: Int): SSLSocket = {
    val context = SSLContext.getInstance("TLS")
    context.init(null, Array[TrustManager](Gullible), null)
    context.getSocketFactory
      .createSocket("localhost", port)
      .asInstanceOf[SSLSocket]
  }

  private object Gullible extends X509ExtendedTrustManager {
    override def getAcceptedIssuers: Array[X509Certificate] = Array.empty
    override def checkClientTrusted(
        chain: Array[X509Certificate],
        kind: String
    ): Unit = ()
    override def checkServerTrusted(
        chain: Array[X509Certificate],
        kind: String
    ): Unit = ()
    override def checkClientTrusted(
        chain: Array[X509Certificate],
        kind: String,
        socket: Socket
    ): Unit = ()
    override def checkServerTrusted(
        chain: Array[X509Certificate],
        kind: String,
        socket: Socket
    ): Unit = ()
    override def checkClientTrusted(
        chain: Array[X509Certificate],
        kind: String,
        engine: SSLEngine
    ): Unit = ()
    override def checkServerTrusted(
        chain: Array[X509Certificate],
        kind: String,
        engine: SSLEngine
    ): Unit = ()
  }
}
