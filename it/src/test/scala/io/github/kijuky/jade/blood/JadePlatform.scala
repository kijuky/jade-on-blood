package io.github.kijuky.jade.blood

import jade.Boot
import jade.core.ProfileImpl
import jade.core.Runtime
import jade.wrapper.AgentContainer

import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import scala.annotation.tailrec
import scala.util.Using

/** この JVM で動かす、オリジナルの JADE のメインコンテナーと、テストの話し相手のエージェント。`keys` を渡すと、TLS で待ち受けます。`outside` を渡すと、ほかのプラットフォームともやり取りします。`joining` は、最初に参加する Blood のコンテナーの種類です。
  */
class JadePlatform(
    keys: Option[KeyStore] = None,
    outside: Option[Outside] = None,
    joining: Joining = Joining.Split
) extends JadeDesk {

  val port: Int = JadePlatform.freePort()

  /** `BEManagementService` のポートです。接続の一時休止を受け付けるのは、こちらだけです。 */
  val restfulPort: Int = JadePlatform.freePort()
  // JADE は、待ち受けを始めるときに読む
  keys.foreach(
    _.properties.foreach((name, value) => System.setProperty(name, value))
  )
  override protected val container: AgentContainer =
    Runtime
      .instance()
      .createMainContainer(
        ProfileImpl(
          Boot.parseCmdLineArgs(
            (JadeOptions.main(port, outside) ++
              JadeOptions.restful(
                restfulPort,
                keys.exists(_.needsVisitor)
              ) ++
              keys.fold(Nil)(_ => JadeOptions.secure(port))).toArray
          )
        )
      )
  begin()

  override protected def member: String = joining.container(port)

  override protected def stop(): Unit = shutdown()
}

object JadePlatform {
  private val used = ConcurrentHashMap.newKeySet[Int]()

  /** 空いているポートです。閉じてから渡すので、同じ番号がまた選ばれることがあります。一度渡したものは、渡しません。 */
  @tailrec
  def freePort(): Int = {
    val port =
      Using.resource(ServerSocket(0, 1, InetAddress.getLoopbackAddress))(
        _.getLocalPort
      )
    if (used.add(port)) port else freePort()
  }
}
