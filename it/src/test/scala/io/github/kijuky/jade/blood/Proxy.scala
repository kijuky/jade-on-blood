package io.github.kijuky.jade.blood

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.time.Clock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import scala.annotation.tailrec
import scala.util.Using

/** FrontEnd とメインコンテナーの間に立ち、中継しながら、接続を切ったり返事をなくしたりします。 */
abstract class Proxy(target: Int) extends AutoCloseable {
  private val loopback = InetAddress.getLoopbackAddress
  private val server = ServerSocket(0, 50, loopback)
  private val open = ConcurrentHashMap[Side, Seq[Socket]]()
  private val losses = ConcurrentHashMap.newKeySet[Side]()
  private val clock = Clock.systemUTC()
  private val resumeAt = AtomicLong()
  private val gate = AtomicReference(CountDownLatch(0))
  val port: Int = server.getLocalPort

  start(() => {
    accepting()
  })

  /** 新しい接続の向きを見分けます。見分けるために読んだものは、`back` へ送ります。 */
  protected def identify(front: Socket, back: Socket): Side

  /** 切れるまで中継します。`answers` は、この向きに流れる返事が、コマンドへの返事かどうかです。 */
  protected def pump(
      side: Side,
      from: Socket,
      to: Socket,
      answers: Boolean
  ): Unit

  /** なくすように頼まれた返事なら、接続を切ります。 */
  protected def lose(side: Side): Boolean = {
    val lost = losses.remove(side)
    if (lost) {
      cut(side)
    }
    lost
  }

  protected def isOpen(side: Side): Boolean = open.containsKey(side)

  /** 今の接続を切り、少しの間つながらないようにします。 */
  def cut(sides: Side*): Unit = {
    // テストが切れている間に送れるように、間を空ける
    resumeAt.set(clock.millis() + Proxy.OutageMillis)
    sides.foreach(side =>
      Option(open.remove(side)).toSeq.flatten.foreach(_.close())
    )
  }

  /** [[unblock]] するまで、新しい接続を通しません。 */
  def block(): Unit = gate.set(CountDownLatch(1))

  def unblock(): Unit = gate.get().countDown()

  /** 次の返事を届けずに、その接続を切ります。送った側からは、届いたのかどうか分かりません。 */
  def loseNextResponse(side: Side): Unit = losses.add(side)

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
        val side = identify(front, back)
        val sockets = Seq(front, back)
        open.put(side, sockets)
        start(() => {
          Using.resource(front)(_ => {
            pump(side, back, front, answers = side == Side.Out)
          })
        })
        try pump(side, front, back, answers = side == Side.Inp)
        finally { val _ = open.remove(side, sockets) }
      })
    })
}

object Proxy {
  private val OutageMillis = 500L
}
