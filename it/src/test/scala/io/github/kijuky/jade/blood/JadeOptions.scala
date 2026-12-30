package io.github.kijuky.jade.blood

import java.nio.file.Files

/** JADE の起動の引数です。 */
object JadeOptions {
  private val services =
    "jade.core.event.NotificationService;jade.core.messaging.TopicManagementService"

  /** `BEManagementService` の引数です。 */
  def restful(port: Int): Seq[String] = {
    val service = "jade_imtp_leap_nio_BEManagementService"
    Seq(
      s"-${service}_local-port",
      port.toString,
      s"-${service}_local-host",
      "127.0.0.1",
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

  /** `port` のメインコンテナーに参加する、通常のコンテナーの起動の引数です。 */
  def guest(port: Int): Seq[String] =
    Seq("-container", "-host", "127.0.0.1", "-port", port.toString) ++
      Seq("-local-host", "127.0.0.1", "-services") ++
      Seq(s"$services;jade.core.mobility.AgentMobilityService")
}
