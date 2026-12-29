package io.github.kijuky.jade.blood

import jade.imtp.leap.JICP.JICPPacket
import jade.imtp.leap.JICP.JICPProtocol

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.time.Clock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import scala.annotation.tailrec
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** FrontEnd とメインコンテナーの間に立ち、JICP のパケットを中継しながら、接続を切ったりパケットをなくしたりします。 */
class Relay(target: Int) extends AutoCloseable {
  import Relay.*

  private val loopback = InetAddress.getLoopbackAddress
  private val server = ServerSocket(0, 50, loopback)
  private val open = ConcurrentHashMap[Side, Seq[Socket]]()
  private val losses = ConcurrentHashMap.newKeySet[Side]()
  private val marks = ConcurrentHashMap.newKeySet[Side]()
  private val log = ConcurrentLinkedQueue[Passed]()
  private val clock = Clock.systemUTC()
  private val resumeAt = AtomicLong()
  private val gate = AtomicReference(CountDownLatch(0))
  val port: Int = server.getLocalPort

  start(() => {
    accepting()
  })

  /** 今の接続を切り、少しの間つながらないようにします。 */
  def cut(sides: Side*): Unit = {
    // テストが切れている間に送れるように、間を空ける
    resumeAt.set(clock.millis() + Relay.OutageMillis)
    sides.foreach(side =>
      Option(open.remove(side)).toSeq.flatten.foreach(_.close())
    )
  }

  /** [[unblock]] するまで、新しい接続を通しません。 */
  def block(): Unit = gate.set(CountDownLatch(1))

  def unblock(): Unit = gate.get().countDown()

  /** 次の返事を届けずに、その接続を切ります。送った側からは、届いたのかどうか分かりません。 */
  def loseNextResponse(side: Side): Unit = losses.add(side)

  /** 次のコマンドに、本文が圧縮されている印を付けます。本文は変えません。 */
  def markNextCommand(side: Side): Unit = marks.add(side)

  /** これまでに通ったパケットです。なくした返事は含みません。 */
  def passed: Seq[Passed] = log.asScala.toSeq

  override def close(): Unit = {
    server.close()
    unblock()
    cut(Side.values*)
  }

  private def start(body: () => Unit): Unit =
    Thread
      .ofVirtual()
      .start(() => {
        // 接続が切れるのは、このテストでは普通のこと
        try body()
        catch { case _: IOException => () }
      })

  @tailrec
  private def accepting(): Unit = {
    val front = server.accept()
    start(() => {
      join(front)
    })
    accepting()
  }

  private def join(front: Socket): Unit =
    Using.resource(front)(_ => {
      gate.get().await()
      Thread.sleep(0L.max(resumeAt.get - clock.millis()))
      Using.resource(Socket(loopback, target))(back => {
        val first = JICPPacket.readFrom(front.getInputStream)
        val side =
          if (
            first.getType == JICPProtocol.CONNECT_MEDIATOR_TYPE &&
            first.getData.head == 1
          ) { Side.Inp }
          else { Side.Out }
        send(first, back)
        open.put(side, Seq(front, back))
        start(() => {
          Using.resource(front)(_ => {
            pump(side, back, front, answers = side == Side.Out)
          })
        })
        pump(side, front, back, answers = side == Side.Inp)
      })
    })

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

  // answers は、この向きに流れる返事が、コマンドへの返事かどうか
  @tailrec
  private def pump(
      side: Side,
      from: Socket,
      to: Socket,
      answers: Boolean
  ): Unit = {
    val packet = JICPPacket.readFrom(from.getInputStream)
    val response = packet.getType == JICPProtocol.RESPONSE_TYPE
    if (answers && response && losses.remove(side)) {
      cut(side)
    } else {
      log.add(Passed(side, packet.getType, packet.getSessionID))
      val command = packet.getType == JICPProtocol.COMMAND_TYPE
      val marked = !answers && command && marks.remove(side)
      send(if (marked) compressed(packet) else packet, to)
      pump(side, from, to, answers)
    }
  }
}

object Relay {
  private val OutageMillis = 500L

  /** FrontEnd から見た、コマンドの向き。 */
  enum Side {
    case Out, Inp
  }

  /** 通ったパケットの、接続と種類と番号。 */
  final case class Passed(side: Side, kind: Byte, session: Byte)
}
