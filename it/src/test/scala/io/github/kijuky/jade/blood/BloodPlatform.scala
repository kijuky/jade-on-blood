package io.github.kijuky.jade.blood

/** Blood で書いたメインコンテナー `blood` と、それに参加した、オリジナルの JADE の通常のコンテナー。話し相手は、JADE の側に居ます。 */
class BloodPlatform private (val lead: Program, port: Int, joining: Joining)
    extends JadeGuest(port) {
  override protected def member: String =
    joining match {
      case Joining.Split => joining.container(port)
      case Joining.Full  => super.member
    }

  override def close(): Unit =
    try super.close()
    finally lead.close()
}

object BloodPlatform {

  /** `joining` は、最初に参加する Blood のコンテナーの種類です。 */
  def apply(joining: Joining = Joining.Full): BloodPlatform = {
    val port = JadePlatform.freePort()
    new BloodPlatform(Joining.lead(port, "lead"), port, joining)
  }
}
