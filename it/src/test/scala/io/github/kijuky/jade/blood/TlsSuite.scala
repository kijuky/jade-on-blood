package io.github.kijuky.jade.blood

import munit.FunSuite

/** FrontEnd の証明書を求めない口につなぎます。 */
class TlsSuite extends FunSuite with TlsTests {
  override protected def visitor: Option[KeyStore] = None
}
