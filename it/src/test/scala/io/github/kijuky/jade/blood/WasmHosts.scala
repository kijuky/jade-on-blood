package io.github.kijuky.jade.blood

import java.nio.file.Path
import scala.util.Using

/** WASM のエージェントを動かす、同じプラットフォームの Blood のコンテナーの用意のしかたです。 */
trait WasmHosts extends WasmAgents {

  /** コンテナーの名前と、その受け入れエージェントです。 */
  protected final case class Site(
      container: String,
      dock: String,
      program: Program
  )

  /** メインコンテナーと、テストの話し相手の用意のしかたです。 */
  protected enum Lead {
    case Jade, Blood

    def use(module: Path)(body: JadeDesk => Unit): Unit =
      this match {
        case Jade =>
          Using.resource(JadePlatform(joining = Joining.Full))(body)
        case Blood =>
          val port = JadePlatform.freePort()
          Using.resource(
            Program.exampleIn(Map("JADE_MAIN" -> "net"))(
              "wasm_host",
              port,
              "-",
              module.toString,
              "net"
            )
          )(blood => {
            blood.await("ready on net")
            Using.resource(JadeGuest(port))(body)
          })
      }
  }

  /** 通常のコンテナーのホストです。`from` のプラットフォームから受け入れます。 */
  protected def withHost(
      desk: JadeDesk,
      name: String,
      module: Path,
      accepting: Boolean = true,
      through: Option[Int] = None
  )(body: Site => Unit): Unit = {
    val before = desk.containers().toSet
    val platform = desk.platform
    val environment =
      Map(
        "JADE_LISTEN" -> JadePlatform.freePort().toString,
        "WASM_ANSWER_MS" -> "3000"
      )
    val from = Option.when(accepting)(platform).toSeq
    Using.resource(
      Program.exampleIn(environment)(
        "wasm_host",
        through.getOrElse(desk.port),
        name,
        module.toString +: from*
      )
    )(blood => {
      blood.await(s"ready on $platform")
      val container = (desk.containers().toSet -- before).head
      body(Site(container, s"wasm-dock-$container@$platform", blood))
    })
  }

  protected def withHosts(lead: Lead, module: Path)(
      body: (JadeDesk, Site, Site) => Unit
  ): Unit =
    lead.use(module)(desk => {
      withHost(desk, "counter", module)(first => {
        // 2 つ目は、モジュールを持っていない
        withHost(desk, "", module)(second => {
          body(desk, first, second)
        })
      })
    })

  protected def ask(desk: JadeDesk, content: String): Option[String] = {
    desk.tell("counter", content)
    desk.nextContent()
  }

  protected def go(dock: String) = s"go ( agent-identifier :name $dock )"
}
