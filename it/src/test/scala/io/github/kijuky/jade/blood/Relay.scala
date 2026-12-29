package io.github.kijuky.jade.blood

import jade.imtp.leap.JICP.JICPPacket
import jade.imtp.leap.JICP.JICPProtocol

import java.io.ByteArrayOutputStream
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import scala.annotation.tailrec
import scala.jdk.CollectionConverters.*

/** 平文の接続を、JICP のパケットを読みながら中継します。 */
class Relay(target: Int) extends Proxy(target) {
  import Relay.*

  private val marks = ConcurrentHashMap.newKeySet[Side]()
  private val log = ConcurrentLinkedQueue[Passed]()

  /** 次のコマンドに、本文が圧縮されている印を付けます。本文は変えません。 */
  def markNextCommand(side: Side): Unit = marks.add(side)

  /** これまでに通ったパケットです。なくした返事は含みません。 */
  def passed: Seq[Passed] = log.asScala.toSeq

  override protected def identify(front: Socket, back: Socket): Side = {
    val first = JICPPacket.readFrom(front.getInputStream)
    send(first, back)
    if (
      first.getType == JICPProtocol.CONNECT_MEDIATOR_TYPE &&
      first.getData.head == 1
    ) { Side.Inp }
    else { Side.Out }
  }

  // BEManagementService は、頭の部分が分かれて届くと読めないので、まとめて書く
  private def send(packet: JICPPacket, to: Socket): Unit = {
    val bytes = ByteArrayOutputStream()
    packet.writeTo(bytes)
    bytes.writeTo(to.getOutputStream)
  }

  private def compressed(packet: JICPPacket): JICPPacket = {
    val info = packet.getInfo | JICPProtocol.COMPRESSED_INFO
    val marked =
      JICPPacket(
        packet.getType,
        info.toByte,
        packet.getRecipientID,
        packet.getData
      )
    marked.setSessionID(packet.getSessionID)
    marked
  }

  @tailrec
  override final protected def pump(
      side: Side,
      from: Socket,
      to: Socket,
      answers: Boolean
  ): Unit = {
    val packet = JICPPacket.readFrom(from.getInputStream)
    val response = packet.getType == JICPProtocol.RESPONSE_TYPE
    if (!(answers && response && lose(side))) {
      log.add(Passed(side, packet.getType, packet.getSessionID))
      val command = packet.getType == JICPProtocol.COMMAND_TYPE
      val marked = !answers && command && marks.remove(side)
      send(if (marked) compressed(packet) else packet, to)
      pump(side, from, to, answers)
    }
  }
}

object Relay {

  /** 通ったパケットの、接続と種類と番号。 */
  final case class Passed(side: Side, kind: Byte, session: Byte)
}
