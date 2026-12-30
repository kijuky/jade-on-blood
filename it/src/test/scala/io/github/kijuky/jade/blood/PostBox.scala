package io.github.kijuky.jade.blood

import jade.domain.FIPAAgentManagement.Envelope
import jade.lang.acl.ACLMessage
import jade.lang.acl.StringACLCodec
import jade.mtp.http.HTTPIO
import jade.mtp.http.XMLCodec

import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.net.InetAddress
import java.net.ServerSocket
import javax.xml.parsers.SAXParserFactory
import scala.util.Using

/** Blood の送ったメッセージを、JADE の MTP の部品で読むエンドポイント。読めたものは、エージェントには渡さずに、そのまま返します。 */
class PostBox(outside: Outside) extends AutoCloseable {
  private val door =
    ServerSocket(outside.port, 10, InetAddress.getLoopbackAddress)
  door.setSoTimeout(20000)

  /** 次に届いたものの、エンベロープとメッセージです。 */
  def next(): (Envelope, ACLMessage) =
    Using.resource(door.accept())(client => {
      val (xml, kind) = (new StringBuffer, new StringBuffer)
      val payload = ByteArrayOutputStream()
      val answer = HTTPIO.readAll(client.getInputStream, xml, payload, kind)
      HTTPIO.writeAll(
        client.getOutputStream,
        HTTPIO.createHTTPResponse(answer, HTTPIO.CLOSE)
      )
      val parser =
        SAXParserFactory.newInstance.newSAXParser.getXMLReader.getClass
      val envelope =
        XMLCodec(parser.getName).parse(StringReader(xml.toString))
      val message =
        StringACLCodec().decode(
          payload.toByteArray,
          envelope.getPayloadEncoding
        )
      (envelope, message)
    })

  override def close(): Unit = door.close()
}
