package io.github.kijuky.jade.blood

/** Blood で書いたエージェントの、プラットフォームへの参加のしかた。 */
enum Joining {

  /** 分割コンテナーの FrontEnd。 */
  case Split

  /** 通常のコンテナー。 */
  case Full

  private def environment: Map[String, String] =
    this match {
      case Split => Map.empty
      case Full  => Map("JADE_LISTEN" -> JadePlatform.freePort().toString)
    }

  /** 最初につながったコンテナーの、メインコンテナーから見た名前です。 */
  def container(port: Int): String =
    this match {
      case Split => s"BE-127.0.0.1_$port-1"
      case Full  => "Container-1"
    }

  def probe(
      port: Int,
      name: String,
      more: Map[String, String] = Map.empty
  ): Program =
    Program.probe(port, name, environment ++ more)

  def startProbe(
      port: Int,
      name: String,
      more: Map[String, String] = Map.empty
  ): Program =
    Program.startProbe(port, name, environment ++ more)
}

object Joining {

  /** Blood のメインコンテナーを `port` で動かします。プラットフォームの名前は `net` です。エージェント `name` もそこに居ます。 */
  def lead(
      port: Int,
      name: String,
      more: Map[String, String] = Map.empty
  ): Program =
    Program.probe(port, name, main(more))

  def startLead(port: Int, name: String, more: Map[String, String]): Program =
    Program.startProbe(port, name, main(more))

  private def main(more: Map[String, String]) = more + ("JADE_MAIN" -> "net")
}
