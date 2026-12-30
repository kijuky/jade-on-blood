package io.github.kijuky.jade.blood

import jade.core.AID
import jade.lang.acl.ACLMessage

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration

/** JADE を通さずに HTTP の MTP へ送る、封筒とメッセージです。JADE からは送れない形を試すためのものです。 */
final case class Letter(envelope: String, payload: String) {

  /** `to` へ送り、応答の番号を返します。 */
  def post(to: Outside): Int = {
    val boundary = "=_letter"
    val body =
      s"--$boundary\r\nContent-Type: application/xml\r\n\r\n$envelope\r\n" +
        s"--$boundary\r\nContent-Type: application/text\r\n\r\n$payload\r\n--$boundary--"
    val request =
      HttpRequest
        .newBuilder(URI.create(to.address))
        .timeout(Duration.ofSeconds(20))
        .header("Content-Type", s"""multipart/mixed; boundary="$boundary"""")
        .POST(
          HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)
        )
        .build()
    HttpClient
      .newBuilder()
      .version(HttpClient.Version.HTTP_1_1)
      .build()
      .send(request, HttpResponse.BodyHandlers.discarding())
      .statusCode()
  }
}

object Letter {

  /** `message` を、宛先の 1 人目に届ける、正しい手紙です。 */
  def apply(message: ACLMessage): Letter = {
    val to = message.getAllReceiver.next().asInstanceOf[AID]
    Letter(
      "<envelope><params index=\"1\">" +
        party("to", to) + party("from", message.getSender) +
        "<acl-representation>fipa.acl.rep.string.std</acl-representation>" +
        "<payload-encoding>UTF-8</payload-encoding></params></envelope>",
      message.toString
    )
  }

  private def party(tag: String, id: AID): String = {
    val urls = id.getAddressesArray.map(url => s"<url>$url</url>").mkString
    s"<$tag><agent-identifier><name>${id.getName}</name>" +
      s"<addresses>$urls</addresses></agent-identifier></$tag>"
  }
}
