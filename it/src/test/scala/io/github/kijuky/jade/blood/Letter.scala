package io.github.kijuky.jade.blood

import jade.core.AID
import jade.lang.acl.ACLMessage

import java.net.InetAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import scala.io.Source
import scala.util.Using

/** JADE を通さずに HTTP の MTP へ送る、エンベロープとメッセージです。JADE からは送れない形を試すためのものです。 */
final case class Letter(envelope: String, payload: String) {

  /** `to` へ送り、応答の番号を返します。JADE の応答は本文の長さを言わないので、`HttpClient` では終わりまで読めません。 */
  def post(to: Outside): Int = {
    val boundary = "=_letter"
    val body =
      s"--$boundary\r\nContent-Type: application/xml\r\n\r\n$envelope\r\n" +
        s"--$boundary\r\nContent-Type: application/text\r\n\r\n$payload\r\n--$boundary--\r\n"
    val bytes = body.getBytes(StandardCharsets.UTF_8)
    val head =
      s"POST /acc HTTP/1.1\r\nHost: 127.0.0.1:${to.port}\r\nContent-Length: ${bytes.length}\r\n" +
        s"""Content-Type: multipart/mixed; boundary="$boundary"\r\nConnection: close\r\n\r\n"""
    Using.resource(Socket(InetAddress.getLoopbackAddress, to.port))(socket => {
      socket.setSoTimeout(20000)
      socket.getOutputStream
        .write(head.getBytes(StandardCharsets.US_ASCII) ++ bytes)
      Source.fromInputStream(socket.getInputStream, "ISO-8859-1").getLines()
        .next().split(' ')(1).toInt
    })
  }
}

object Letter {

  /** `message` を、宛先の 1 人目に届ける、正しいエンベロープです。 */
  def apply(message: ACLMessage): Letter = {
    val to = message.getAllReceiver.next().asInstanceOf[AID]
    Letter(
      "<envelope><params index=\"1\">" +
        party("to", to) + party("from", message.getSender) +
        "<acl-representation>fipa.acl.rep.string.std</acl-representation>" +
        "<payload-encoding>UTF-8</payload-encoding>" +
        // JADE は、これが無いと、だれにも届けない
        party("intended-receiver", to) + "</params></envelope>",
      message.toString
    )
  }

  private def party(tag: String, id: AID): String = {
    val urls = id.getAddressesArray.map(url => s"<url>$url</url>").mkString
    s"<$tag><agent-identifier><name>${id.getName}</name>" +
      s"<addresses>$urls</addresses></agent-identifier></$tag>"
  }
}
