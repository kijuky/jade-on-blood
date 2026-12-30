package io.github.kijuky.jade.blood

import jade.imtp.leap.JICP.JICPCompressor
import jade.imtp.leap.JICP.JICPPacket
import jade.imtp.leap.JICP.JICPProtocol

import java.io.ByteArrayOutputStream
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import scala.annotation.tailrec
import scala.jdk.CollectionConverters.*

/** 平文の接続を、JICP のパケットを読みながら中継します。`squeeze` なら、JADE からのコマンドと返事を圧縮します。 */
class Relay(target: Int, squeeze: Boolean = false) extends Proxy(target) {
  import Relay.*

  private val marks = ConcurrentHashMap[Side, Array[Byte] => Array[Byte]]()
  private val joining = AtomicBoolean(false)
  private val held = AtomicReference[Option[JICPPacket]](None)
  private val unanswered = AtomicReference(Seq.empty[String])
  private val log = ConcurrentLinkedQueue[Passed]()

  /** 次のコマンドに、本文が圧縮されている印を付けます。本文は変えません。 */
  def markNextCommand(side: Side): Unit = marks.put(side, identity)

  /** 次のコマンドを、圧縮されたものとしては読めない本文に替えます。 */
  def breakNextCommand(side: Side): Unit =
    marks.put(side, _ => Array(201.toByte))

  /** 次に INP をつなぐとき、その返事を、INP での 1 つ目のコマンドに応えるまで届けません。
    *
    * JADE は、つないだ直後に送るものがあると、まれにこの順になります。
    */
  def holdNextJoin(): Unit = joining.set(true)

  /** `words` をすべて含むコマンドを通したら、その返事をなくし、[[unblock]] するまで、新しい接続を通しません。通常のコンテナーのためのものです。
    */
  def isolateAfter(words: String*): Unit = unanswered.set(words)

  private def isolate(packet: JICPPacket): Unit = {
    val text = String(packet.getData, StandardCharsets.UTF_8)
    val words = unanswered.get
    if (
      words.nonEmpty && words.forall(text.contains) &&
      unanswered.compareAndSet(words, Nil)
    ) {
      block()
      loseNextResponse(Side.Out)
    }
  }

  /** これまでに通ったパケットです。なくした返事は含みません。 */
  def passed: Seq[Passed] = log.asScala.toSeq

  override protected def identify(front: Socket, back: Socket): Side = {
    val first = JICPPacket.readFrom(front.getInputStream)
    // 通常のコンテナーは、1 つのコマンドごとにつなぐ
    if (first.getType == JICPProtocol.COMMAND_TYPE) {
      record(Side.Out, first)
      isolate(first)
    }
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

  private def compressed(packet: JICPPacket, data: Array[Byte]): JICPPacket = {
    val info = packet.getInfo | JICPProtocol.COMPRESSED_INFO
    val marked =
      JICPPacket(packet.getType, info.toByte, packet.getRecipientID, data)
    marked.setSessionID(packet.getSessionID)
    marked
  }

  /** JADE の、使われていない処理で圧縮します。 */
  private def squeezed(packet: JICPPacket): JICPPacket =
    Option(packet.getData).filter(_.nonEmpty).fold(packet)(data =>
      compressed(packet, JICPCompressor.compress(data))
    )

  private def record(side: Side, packet: JICPPacket): Unit = {
    val compressed = (packet.getInfo & JICPProtocol.COMPRESSED_INFO) != 0
    val _ =
      log.add(
        Passed(side, packet.getType, packet.getSessionID, compressed)
      )
  }

  private def forward(
      side: Side,
      packet: JICPPacket,
      to: Socket,
      answers: Boolean
  ): Unit = {
    record(side, packet)
    val command = packet.getType == JICPProtocol.COMMAND_TYPE
    val mark = Option.when(!answers && command)(marks.remove(side))
    val fromJade = answers == (side == Side.Out)
    val changed =
      mark.flatMap(Option(_)) match {
        case Some(change) => compressed(packet, change(packet.getData))
        case None => if (squeeze && fromJade) squeezed(packet) else packet
      }
    send(changed, to)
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
    val joined = side == Side.Inp && !answers && response
    if (!(answers && response && lose(side))) {
      if (joined && joining.getAndSet(false)) held.set(Some(packet))
      else forward(side, packet, to, answers)
      if (side == Side.Inp && answers) {
        held.getAndSet(None).foreach(send(_, from))
      }
      pump(side, from, to, answers)
    }
  }
}

object Relay {

  /** 通ったパケットの、接続と種類と番号と、圧縮されていたか。 */
  final case class Passed(
      side: Side,
      kind: Byte,
      session: Byte,
      compressed: Boolean
  )
}
