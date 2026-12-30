package io.github.kijuky.jade.blood

/** Blood で書いたメインコンテナー `blood` と、それに参加した、本物の JADE の通常のコンテナー。話し相手は、JADE の側に居ます。 */
class BloodPlatform private (val lead: Program, port: Int)
    extends JadeGuest(port) {
  override def close(): Unit =
    try super.close()
    finally lead.close()
}

object BloodPlatform {
  def apply(): BloodPlatform = {
    val port = JadePlatform.freePort()
    new BloodPlatform(Joining.lead(port, "lead"), port)
  }
}
