package io.github.kijuky.jade.blood

/** 代表と控えの 2 つのプロセスで動く、日記のエージェント `blood`。
  *
  * 代表は `main` の口から、控えは JADE に直につなぎます。`toStandby` は、代表から控えへの口です。
  */
class Twins(platform: JadePlatform, main: Int) extends AutoCloseable {
  private val leaderPort = JadePlatform.freePort()
  private val standbyPort = JadePlatform.freePort()
  val toStandby: SealedRelay = SealedRelay(standbyPort)
  val leader: Program =
    start(main, s"$leaderPort ${toStandby.port} first")
  val standby: Program = startStandby()
  leader.await("the standby has seq")

  private def start(port: Int, ports: String): Program =
    Program.startProbe(port, "blood", Map("JADE_TWIN" -> ports))

  /** 状態を持たない控えを、もう 1 度動かします。 */
  def startStandby(): Program =
    start(platform.port, s"$standbyPort $leaderPort")

  /** 落とした代表を、状態を持たないまま、もう 1 度動かします。 */
  def restartLeader(): Program =
    start(platform.port, s"$leaderPort ${toStandby.port} first")

  override def close(): Unit = {
    leader.close()
    standby.close()
    toStandby.close()
  }
}
