package io.github.kijuky.jade.blood

import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore as JavaKeyStore
import java.util.Base64
import java.util.UUID
import scala.sys.process.*
import scala.util.Using

/** テストのたびに作る、使い捨ての鍵と、その証明書。`visitor` を渡すと、その証明書を見せない相手を拒否します。 */
class KeyStore(host: String, visitor: Option[KeyStore] = None) {
  private val directory = Files.createTempDirectory("keys")
  private val file = directory.resolve("own.jks")
  private val friends = directory.resolve("friends.jks")
  private val password = UUID.randomUUID().toString
  val certificate: Path = directory.resolve("own.pem")

  /** JADE に鍵の場所を伝える、システムプロパティです。 */
  def properties: Map[String, String] =
    store("keyStore", file) ++ visitor.fold(Map.empty)(_ =>
      store("trustStore", friends)
    )

  private def store(name: String, at: Path): Map[String, String] =
    Map(
      s"javax.net.ssl.$name" -> at.toString,
      s"javax.net.ssl.${name}Password" -> password
    )

  /** 同じ鍵を、JADE の HTTPS の MTP に渡す、起動の引数です。 */
  def door: Seq[String] = {
    val prefix = "-jade_mtp_http_https"
    val own =
      Seq(s"${prefix}_keyStoreFile", file.toString) ++
        Seq(s"${prefix}_keyStorePass", password)
    val friendList = "jade.mtp.http.https.FriendListAuthentication"
    own ++ visitor.fold(Nil)(_ => {
      Seq(s"${prefix}_needClientAuth", "yes") ++
        Seq(s"${prefix}_trustManagerClass", friendList) ++
        Seq(s"${prefix}_friendListFile", friends.toString) ++
        Seq(s"${prefix}_friendListFilePass", password)
    })
  }

  def needsVisitor: Boolean = visitor.nonEmpty

  /** PEM にした鍵です。 */
  lazy val key: Path = {
    val secret = password.toCharArray
    val keys = JavaKeyStore.getInstance("JKS")
    Using.resource(Files.newInputStream(file))(keys.load(_, secret))
    val body =
      Base64
        .getMimeEncoder(64, "\n".getBytes)
        .encodeToString(keys.getKey("own", secret).getEncoded)
    val label = "PRIVATE KEY"
    Files.writeString(
      directory.resolve("own.key"),
      s"-----BEGIN $label-----\n$body\n-----END $label-----\n"
    )
  }

  // JADE は JKS だけを読む
  keytool(
    file,
    s"-genkeypair -alias own -keyalg EC -groupname secp256r1 -validity 2 -dname CN=$host -ext san=dns:$host -storetype JKS -keypass $password"
  )
  keytool(file, s"-exportcert -rfc -alias own -file $certificate")
  visitor.foreach(other => {
    keytool(
      friends,
      s"-importcert -noprompt -alias visitor -storetype JKS -file ${other.certificate}"
    )
  })

  private def keytool(store: Path, arguments: String): Unit = {
    val command =
      s"${System.getProperty("java.home")}/bin/keytool $arguments -keystore $store -storepass $password"
    val _ = command.!!(ProcessLogger(_ => ()))
  }
}
