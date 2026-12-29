package io.github.kijuky.jade.blood

import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import scala.sys.process.*

/** テストのたびに作る、使い捨ての鍵と、その証明書。 */
class KeyStore(host: String) {
  private val directory = Files.createTempDirectory("keys")
  val file: Path = directory.resolve("server.jks")
  val certificate: Path = directory.resolve("server.pem")
  val password: String = UUID.randomUUID().toString

  /** JADE に鍵の場所を伝える、システムプロパティです。 */
  def properties: Map[String, String] =
    Map(
      "javax.net.ssl.keyStore" -> file.toString,
      "javax.net.ssl.keyStorePassword" -> password
    )

  // JADE は JKS だけを読む
  keytool(
    s"-genkeypair -alias server -keyalg EC -groupname secp256r1 -validity 2 -dname CN=$host -ext san=dns:$host -storetype JKS -keypass $password"
  )
  keytool(s"-exportcert -rfc -alias server -file $certificate")

  private def keytool(arguments: String): Unit = {
    val command =
      s"${System.getProperty("java.home")}/bin/keytool $arguments -keystore $file -storepass $password"
    val _ = command.!!(ProcessLogger(_ => ()))
  }
}
