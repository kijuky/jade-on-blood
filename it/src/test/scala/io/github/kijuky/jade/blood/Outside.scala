package io.github.kijuky.jade.blood

import jade.core.AID

/** ほかのプラットフォームから見た、JADE のプラットフォームの名前と、HTTP の MTP のポートです。`keys` を渡すと、HTTPS になります。 */
final case class Outside(
    platform: String,
    port: Int = JadePlatform.freePort(),
    keys: Option[KeyStore] = None
) {
  val address: String =
    if (keys.isEmpty) s"http://127.0.0.1:$port/acc"
    else s"https://localhost:$port/acc"

  def options: Seq[String] =
    Seq(
      "-platform-id",
      platform,
      "-mtps",
      s"jade.mtp.http.MessageTransportProtocol($address)"
    ) ++ keys.fold(Nil)(_.door)

  /** このプラットフォームの `name` の、アドレス付きの ID です。 */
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
