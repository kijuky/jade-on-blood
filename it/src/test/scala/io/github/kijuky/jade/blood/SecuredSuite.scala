package io.github.kijuky.jade.blood

import jade.lang.acl.ACLMessage
import munit.FunSuite

import scala.util.Using

/** Blood のコンテナーどうしを、互いに証明書を確かめる TLS でつなぎます。ほかのプラットフォームとの HTTP の MTP は、平文のままです。 */
class SecuredSuite extends FunSuite {
  private val host = "blood.test"
  private val keys = KeyStore(host)

  private def shown(own: KeyStore, more: (String, String)*) =
    Map(
      "JADE_TLS_NAME" -> host,
      "JADE_HTTPS_ONLY" -> "yes",
      "JADE_HTTPS_OWN" -> own.certificate.toString,
      "JADE_HTTPS_KEY" -> own.key.toString,
      "JADE_HTTPS_TRUSTED" -> keys.certificate.toString
    ) ++ more

  private def withMain(
      more: (String, String)*
  )(body: (Int, Program) => Unit): Unit = {
    val port = JadePlatform.freePort()
    Using.resource(Joining.lead(port, "blood", shown(keys, more*)))(
      body(port, _)
    )
  }

  test("コンテナーが参加し、ほかのプラットフォームともやり取りする") {
    val net = Outside("net")
    withMain("JADE_HTTP" -> net.port.toString, "JADE_HTTPS_PLAIN" -> "yes")(
      (port, _) => {
        Seq(Joining.Full, Joining.Split).foreach(joining => {
          Using.resource(joining.probe(port, s"m-$joining", shown(keys)))(_ => {
            Using.resource(JadePlatform(outside = Some(Outside("home"))))(
              platform => {
                val message = ACLMessage(ACLMessage.REQUEST)
                message.addReceiver(net.agent(s"m-$joining"))
                message.setContent("reach blood hi")
                platform.tell(message)
                assertEquals(platform.nextContent(), Some("heard:hi"))
              }
            )
          })
        })
      }
    )
  }

  test("信用されない証明書のコンテナーと、平文のコンテナーは、参加できない") {
    withMain()((port, _) => {
      val stranger = shown(KeyStore(host))
      Using.resource(Joining.Full.startProbe(port, "x", stranger))(guest => {
        // unknown_ca
        guest.await("Alert { code: 48")
      })
      Using.resource(Joining.Full.startProbe(port, "y"))(guest => {
        intercept[AssertionError](guest.await("registered", 3))
      })
      Using.resource(Joining.Full.probe(port, "z", shown(keys)))(_ => ())
    })
  }
}
