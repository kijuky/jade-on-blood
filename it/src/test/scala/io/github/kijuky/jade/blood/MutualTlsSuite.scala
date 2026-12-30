package io.github.kijuky.jade.blood

import munit.FunSuite

import scala.util.Using

/** FrontEnd の証明書を求める、`BEManagementService` のポートにつなぎます。 */
class MutualTlsSuite extends FunSuite with TlsTests {
  private lazy val me = KeyStore("blood.test")

  override protected def visitor: Option[KeyStore] = Some(me)

  /** `shown` を見せてつなぎ、サンプルが `reason` を出して終わることを確かめます。 */
  private def assertRefused(
      shown: Seq[String],
      reason: String,
      code: Int = 1
  ): Unit = {
    val keys = KeyStore(host, visitor)
    withSecureJade(keys)((port, jade) => {
      Using.resource(startEcho(port, host, keys, shown))(echo => {
        echo.await(reason)
        assertEquals(echo.exitCode(), Some(code))
        assertEquals(jade.output.filter(_.contains("heard")), Nil)
      })
    })
  }

  test("証明書を見せなければ、JADE が拒否する") {
    // certificate_required
    assertRefused(Nil, "Alert { code: 116")
  }

  test("JADE の信用しない証明書を見せれば、拒否される") {
    val stranger = Some(KeyStore("blood.test"))
    // certificate_unknown
    assertRefused(shownBy(stranger, stranger), "Alert { code: 46")
  }

  test("鍵が証明書と合わなければ、つなぐ前に終わる") {
    val shown = shownBy(visitor, Some(KeyStore("blood.test")))
    assertRefused(shown, "not a certificate and its key", 2)
  }
}
