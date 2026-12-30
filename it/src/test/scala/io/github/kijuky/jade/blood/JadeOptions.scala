package io.github.kijuky.jade.blood

import jade.core.BadgeService

import java.nio.file.Files

/** JADE の起動の引数です。 */
object JadeOptions {
  private val services =
    Seq(
      "jade.core.event.NotificationService",
      "jade.core.messaging.TopicManagementService",
      "jade.core.mobility.AgentMobilityService"
    ).mkString(";")

  /** `BEManagementService` の引数です。`needsVisitor` なら、TLS で待ち受けて、相手の証明書を求めます。 */
  def restful(port: Int, needsVisitor: Boolean): Seq[String] = {
    val service = "jade_imtp_leap_nio_BEManagementService"
    val door =
      if (needsVisitor)
        Seq(s"-${service}_accept", s"ssl($port)") ++
          Seq(s"-${service}_ssl_local-host", "127.0.0.1")
      else
        Seq(s"-${service}_local-port", port.toString) ++
          Seq(s"-${service}_local-host", "127.0.0.1")
    door ++ Seq(
      s"-${service}_serversstartwait",
      "0",
      s"-${service}_ticktime",
      "100"
    )
  }

  /** 平文の代わりに、TLS で待ち受ける引数です。 */
  def secure(port: Int): Seq[String] =
    Seq("-icps", s"jade.imtp.leap.JICP.JICPSPeer($port)")

  /** メインコンテナーの起動の引数です。 */
  def main(port: Int, outside: Option[Outside] = None): Seq[String] =
    Seq(
      "-host",
      "127.0.0.1",
      "-port",
      port.toString,
      "-local-host",
      "127.0.0.1",
      "-services",
      s"$services;jade.imtp.leap.nio.BEManagementService",
      "-file-dir",
      s"${Files.createTempDirectory("jade")}/"
    ) ++ outside.fold(Seq("-nomtp"))(_.options)

  /** 落ちたメインコンテナーが起動し直したときに、コンテナーとエージェントを登録し直すサービスです。 */
  private val Recovery = "jade.core.faultRecovery.FaultRecoveryService"

  /** `port` のメインコンテナーに参加する、通常のコンテナーの起動の引数です。`badge` は、`ユーザー名:パスワード` の形の、名乗るユーザーです。 */
  def guest(port: Int, badge: Option[String] = None): Seq[String] =
    Seq("-container", "-host", "127.0.0.1", "-port", port.toString) ++
      Seq("-local-host", "127.0.0.1", "-services") ++
      Seq(
        (Seq(services, Recovery) ++
          badge.map(_ => classOf[BadgeService].getName)).mkString(";")
      ) ++ badge.toSeq.flatMap(Seq("-owner", _))
}
