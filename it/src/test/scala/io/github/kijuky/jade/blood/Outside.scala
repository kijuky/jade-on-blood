package io.github.kijuky.jade.blood

import jade.core.AID

/** ほかのプラットフォームから見た、JADE のプラットフォームの名前と、HTTP の MTP の口です。 */
final case class Outside(
    platform: String,
    port: Int = JadePlatform.freePort()
) {
  private val address = s"http://127.0.0.1:$port/acc"

  def options: Seq[String] =
    Seq(
      "-platform-id",
      platform,
      "-mtps",
      s"jade.mtp.http.MessageTransportProtocol($address)"
    )

  /** このプラットフォームの `name` の、住所付きの ID です。 */
  def agent(name: String): AID = {
    val id = AID(s"$name@$platform", AID.ISGUID)
    id.addAddresses(address)
    id
  }
}

object Outside {

  /** 公開されている JADE 2.0.0 の HTTP の MTP は、JDK の中の XML の読み取り器を名指しで使います。別の JVM の起動に付けます。 */
  val Exports: String =
    "--add-exports=java.xml/com.sun.org.apache.xerces.internal.jaxp=ALL-UNNAMED"
}
