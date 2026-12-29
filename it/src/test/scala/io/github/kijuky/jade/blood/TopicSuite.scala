package io.github.kijuky.jade.blood

import jade.core.messaging.TopicUtility
import jade.lang.acl.ACLMessage
import munit.FunSuite

import scala.util.Using

/** Blood で書いたエージェントが、本物の JADE のトピックを購読します。 */
class TopicSuite extends TopicTests(Joining.Split) {

  test("JADE が起動し直しても、購読が続く") {
    val port = JadePlatform.freePort()
    Using.resource(Relay(port))(relay => {
      Using.resource(Program.asker(port, "blood", "topic subscribe news"))(
        first => {
          first.await("asker is ready")
          Using.resource(Program.probe(relay.port, "blood", topics))(_ => {
            first.await("heard done from blood")
            relay.block()
            first.crash()
            Using.resource(Program.asker(port, "news@TOPIC_", "hello"))(
              second => {
                second.await("asker is ready")
                relay.unblock()
                second.await("heard heard:hello from blood")
              }
            )
          })
        }
      )
    })
  }
}

/** 同じことを、通常のコンテナーで確かめます。 */
class FullTopicSuite extends TopicTests(Joining.Full)

abstract class TopicTests(joining: Joining) extends FunSuite {
  protected val topics: Map[String, String] = Map("JADE_TOPICS" -> "1")

  private def tellTopic(platform: JadePlatform, content: String): Unit = {
    val message = ACLMessage(ACLMessage.INFORM)
    message.addReceiver(TopicUtility.createTopic("news"))
    message.setContent(content)
    platform.tell(message)
  }

  test("購読している間だけ、トピックのメッセージが届く") {
    Using.resource(JadePlatform())(platform => {
      Using.resource(joining.probe(platform.port, "blood", topics))(_ => {
        platform.tell("blood", "topic subscribe news")
        assertEquals(platform.nextContent(), Some("done"))
        tellTopic(platform, "first")
        assertEquals(platform.nextContent(), Some("heard:first"))

        platform.tell("blood", "topic unsubscribe news")
        assertEquals(platform.nextContent(), Some("done"))
        tellTopic(platform, "second")
        assertEquals(platform.nextContent(seconds = 2), None)
      })
    })
  }

  test("別の FrontEnd のエージェントが送っても届く") {
    Using.resource(JadePlatform())(platform => {
      Using.resource(joining.probe(platform.port, "reader", topics))(_ => {
        platform.tell("reader", "topic subscribe news")
        assertEquals(platform.nextContent(), Some("done"))
        Using.resource(joining.probe(platform.port, "writer", topics))(_ => {
          platform.tell("writer", "topic publish news hello")
          val answers = Seq.fill(2)(platform.nextContent()).flatten
          assertEquals(answers.toSet, Set("done", "heard:hello"))
        })
      })
    })
  }
}
