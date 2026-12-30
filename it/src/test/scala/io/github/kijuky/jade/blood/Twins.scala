package io.github.kijuky.jade.blood

/** リーダーとレプリカの 2 つのプロセスで動く、日記のエージェント `blood`。
  *
  * リーダーは `main` のポートから、レプリカは JADE に直につなぎます。`toStandby` は、リーダーからレプリカへのポートです。
  *
  * `environment` は、両方に渡す環境変数です。`created` なら、AMS から作成されるのを待ちます。
  */
class Twins(
    platform: JadePlatform,
    main: Int,
    environment: Map[String, String] = Map.empty,
    created: Boolean = false
) extends AutoCloseable {
  private val leaderPort = JadePlatform.freePort()
  private val standbyPort = JadePlatform.freePort()
  val toStandby: SealedRelay = SealedRelay(standbyPort)
  val leader: Program =
    start(main, s"$leaderPort ${toStandby.port} first")
  val standby: Program = startStandby()
  leader.await("the standby has seq")

  private def start(
      port: Int,
      ports: String,
      more: Map[String, String] = Map.empty
  ): Program =
    Program.startProbe(
      port,
      "blood",
      environment ++ more +
        ("JADE_TWIN" -> (if (created) s"$ports created" else ports))
    )

  /** 状態を持たないレプリカを、もう 1 度動かします。 */
  def startStandby(more: Map[String, String] = Map.empty): Program =
    start(platform.port, s"$standbyPort $leaderPort", more)

  /** 落としたリーダーを、状態を持たないまま、もう 1 度動かします。 */
  def restartLeader(): Program =
    start(platform.port, s"$leaderPort ${toStandby.port} first")

  override def close(): Unit = {
    leader.close()
    standby.close()
    toStandby.close()
  }
}
