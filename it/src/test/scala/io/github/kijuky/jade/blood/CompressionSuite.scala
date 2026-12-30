package io.github.kijuky.jade.blood

import jade.imtp.leap.JICP.JICPProtocol
import munit.FunSuite

import scala.util.Using

/** 本文を圧縮した JICP のパケット。JADE は使わないので、JADE の中に残っている処理で、中継するときに圧縮します。 */
class CompressionSuite extends FunSuite {
  private def withEcho(squeeze: Boolean)(
      body: (JadePlatform, Relay, Program) => Unit
  ): Unit =
    Using.resource(JadePlatform())(platform => {
      Using.resource(Relay(platform.port, squeeze))(relay => {
        Using.resource(Program.probe(relay.port, "blood"))(blood => {
          assertEchoed(platform, "ready")
          body(platform, relay, blood)
        })
      })
    })

  private def assertEchoed(platform: JadePlatform, content: String): Unit = {
    platform.tell("blood", content)
    assertEquals(platform.nextContent(), Some(s"heard:$content"))
  }

  test("圧縮されて届いたコマンドと返事を読む") {
    withEcho(squeeze = true)((platform, _, _) => {
      val words = (1 to 2000).map(n => s"語-$n word${n % 7}")
      Seq("短い", words.mkString(" "), "あ" * 100_000)
        .foreach(assertEchoed(platform, _))
    })
  }

  test("元に戻せないコマンドを拒否しても、接続は続き、再接続すれば届く") {
    withEcho(squeeze = false)((platform, relay, blood) => {
      relay.breakNextCommand(Side.Inp)
      platform.tell("blood", "broken")
      blood.await("cannot decompress a packet")
      relay.cut(Side.Inp)
      assertEquals(platform.nextContent(), Some("heard:broken"))
    })
  }

  test("JADE は、圧縮の印があっても、圧縮されていないものとして読む") {
    withEcho(squeeze = false)((platform, relay, _) => {
      relay.markNextCommand(Side.Out)
      assertEchoed(platform, "plain")
    })
  }

  test("Blood のコンテナーどうしなら、圧縮して送り、返事も圧縮して返す") {
    Using.resource(BloodPlatform())(platform => {
      Using.resource(Relay(platform.port))(relay => {
        val compress = Map("JADE_COMPRESS" -> "1")
        val names = (1 to 20).map(n => s"book-shop-$n").mkString(",")
        Using.resource(Joining.Full.probe(relay.port, "seller", compress))(
          _ => {
            platform.tell("seller", s"df register book $names")
            // `seller` の返事は圧縮されていて、JADE には読めない
            Iterator
              .continually(platform.searchDf("book"))
              .find(_.nonEmpty)
            // `lead` は、メインコンテナーに居る
            platform.tell("lead", "df search book")
            assertEquals(
              platform.nextContent(),
              Some(s"seller:book:$names")
            )
          }
        )
        val kinds = relay.passed.filter(_.compressed).map(_.kind).toSet
        assertEquals(
          kinds,
          Set(JICPProtocol.COMMAND_TYPE, JICPProtocol.RESPONSE_TYPE)
        )
      })
    })
  }
}
