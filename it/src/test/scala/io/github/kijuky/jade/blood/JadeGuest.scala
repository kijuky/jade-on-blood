package io.github.kijuky.jade.blood

import jade.Boot
import jade.core.ProfileImpl
import jade.core.Runtime
import jade.wrapper.AgentContainer

/** この JVM で動かす、オリジナルの JADE の通常のコンテナーと、テストの話し相手のエージェント。`port` のメインコンテナーに参加します。`badge` は、名乗るユーザーです。 */
class JadeGuest(val port: Int, badge: Option[String] = None) extends JadeDesk {
  override protected val container: AgentContainer =
    Runtime
      .instance()
      .createAgentContainer(
        ProfileImpl(
          Boot.parseCmdLineArgs(
            (JadeOptions.guest(port, badge) ++
              Seq("-local-port", JadePlatform.freePort().toString)).toArray
          )
        )
      )
  begin()

  /** メインコンテナーの決めた、コンテナーの名前です。 */
  def name: String = container.getContainerName

  /** Blood のメインコンテナーに、このコンテナーの次に参加したものです。 */
  override protected def member: String = "Container-2"

  override protected def stop(): Unit = container.kill()
}
