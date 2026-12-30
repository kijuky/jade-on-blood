package io.github.kijuky.jade.blood

import jade.core.AID
import jade.lang.acl.ACLMessage
import munit.FunSuite

import scala.util.Using

/** Blood で書いたエージェントが、通常のコンテナーとして、オリジナルの JADE に参加します。分割コンテナーと違うところだけを確かめます。 */
class FullSuite extends FunSuite {
  private def ask(
      platform: JadePlatform,
      to: AID,
      content: String
  ): Option[(String, String)] = {
    val message = ACLMessage(ACLMessage.REQUEST)
    message.addReceiver(to)
    message.setContent(content)
    platform.tell(message)
    platform.next().map(m => (m.getSender.getName, m.getContent))
  }

  test("JADE の別のコンテナーと、直接やり取りする") {
    Using.resource(JadePlatform())(platform => {
      Using.resource(Joining.Full.probe(platform.port, "blood"))(_ => {
        Using.resource(Program.peer(platform.port, "blood", "hello"))(peer => {
          peer.await("heard heard:hello from blood")
        })
      })
    })
  }

  test("ほかのプラットフォームから届き、返事は日本語でもそのまま届く") {
    val home = Outside("home")
    val away = Outside("away")
    val port = JadePlatform.freePort()
    Using.resource(JadePlatform(outside = Some(home)))(platform => {
      Using.resource(Program.platform(port, away))(_ => {
        Using.resource(Joining.Full.probe(port, "blood"))(_ => {
          val blood = away.agent("blood")
          val name = "blood@away"
          assertEquals(
            ask(platform, blood, "hi"),
            Some((name, "heard:hi"))
          )
          assertEquals(
            ask(platform, blood, "kanji"),
            Some((name, "日本語😀"))
          )
        })
      })
    })
  }

  test("溜まってまとめて届くメッセージも、順番どおりに受け取る") {
    Using.resource(JadePlatform())(platform => {
      Using.resource(Joining.Full.probe(platform.port, "blood"))(blood => {
        // 止まっている間に、JADE の側で溜まる
        blood.freeze()
        val contents = (1 to 300).map(n => s"m$n")
        contents.foreach(platform.tell("blood", _))
        assertEquals(platform.nextContent(seconds = 1), None)
        blood.thaw()
        assertEquals(
          contents.flatMap(_ => platform.nextContent()),
          contents.map(content => s"heard:$content")
        )
      })
    })
  }

  test("落ちると、メインコンテナーが気付いて外す") {
    Using.resource(JadePlatform())(platform => {
      Using.resource(Joining.Full.probe(platform.port, "blood"))(blood => {
        blood.crash()
        platform.tell("blood", "anyone?")
        val answer = platform.next().getOrElse(fail("通知がありません"))
        assertEquals(answer.getPerformative, ACLMessage.FAILURE)
        platform.awaitGone("blood")
      })
    })
  }

  test("JADE が落ちて起動し直すと、参加し直して登録し直す") {
    val port = JadePlatform.freePort()
    val alert = Map("JADE_KEEP_ALIVE_MS" -> "500")
    Using.resource(Relay(port))(relay => {
      Using.resource(Program.asker(port, "blood", "hello"))(first => {
        first.await("asker is ready")
        Using.resource(Joining.Full.probe(relay.port, "blood", alert))(
          blood => {
            first.await("heard heard:hello from blood")
            relay.block()
            first.crash()
            Using.resource(Program.asker(port, "blood", "again"))(second => {
              second.await("asker is ready")
              relay.unblock()
              blood.await("registering blood again")
              second.await("heard heard:again from blood")
            })
          }
        )
      })
    })
  }

  test("メインコンテナーが落ちると、バックアップに引き継がれても続ける") {
    val (first, second) = (JadePlatform.freePort(), JadePlatform.freePort())
    Using.resource(Program.replicated(first))(main => {
      main.await("Main-Container@127.0.0.1 is ready")
      Using.resource(Program.backup(second, first, "blood", "hello"))(
        backup => {
          backup.await("asker is ready")
          val others = Map("JADE_OTHER_PORT" -> second.toString)
          Using.resource(Joining.Full.probe(first, "blood", others))(blood => {
            backup.await("heard heard:hello from blood")
            main.crash()
            blood.await("is gone, now")
            // 引き継いだバックアップを通して、よそへの送信もできる
            Using.resource(Joining.Full.probe(second, "other"))(_ => {
              (1 to 5).foreach(_ => {
                backup.await("heard heard:hello from blood")
              })
            })
          })
        }
      )
    })
  }
}
