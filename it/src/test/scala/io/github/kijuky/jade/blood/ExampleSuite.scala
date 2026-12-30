package io.github.kijuky.jade.blood

import munit.FunSuite

import scala.util.Using

/** サンプルの実行ファイルを、平文でつなぎます。TLS のサンプルは [[TlsSuite]] で確かめます。 */
class ExampleSuite extends FunSuite {
  test("平文でつなぐ") {
    Using.resource(JadePlatform())(platform => {
      Using.resource(Program.example("echo_tcp", platform.port, "blood"))(
        echo => {
          echo.await("registered blood@")
          platform.tell("blood", "hello")
          assertEquals(platform.nextContent(), Some("echo:hello"))
          platform.tell("blood", "stop")
          assertEquals(echo.exitCode(), Some(0))
        }
      )
    })
  }
}
