package io.github.kijuky.jade.blood

import io.github.kijuky.jade.wasm.common.AgentCode
import io.github.kijuky.jade.wasm.common.Need
import io.github.kijuky.jade.wasm.common.Permission
import jade.core.AID
import jade.lang.acl.ACLMessage

import java.nio.file.Path

/** テストに使う、数えるエージェントのモジュールと、その動かし方です。 */
trait WasmAgents {

  /** テストの JADE の、外から見た名前です。 */
  protected val home: Outside = Outside("home")

  protected val needs =
    Seq(
      Need.required(Permission.sendToAnyone),
      Need.required(Permission.moveAnywhere)
    )

  protected def code(file: Path): AgentCode =
    AgentCode.read("Counter", "", file, needs*)

  protected val modules =
    Seq(
      "C" -> Path.of(
        System.getProperty("jade.source"),
        "jade-wasm-common/src/test/resources/counter.wasm"
      ),
      "Blood" -> Path.of(System.getProperty("blood.build"), "counter.wasm")
    )

  protected def asking(to: AID, content: String): ACLMessage = {
    val message = ACLMessage(ACLMessage.REQUEST)
    message.addReceiver(to)
    message.setContent(content)
    message
  }

  protected def ask(
      platform: JadePlatform,
      to: AID,
      content: String
  ): (String, String) = {
    platform.tell(asking(to, content))
    val answer =
      platform.next().getOrElse(throw AssertionError(s"$content の返事がありません"))
    (answer.getSender.getName, answer.getContent)
  }
}
