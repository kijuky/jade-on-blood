package io.github.kijuky.jade.blood

import munit.FunSuite

import scala.util.Using

/** Blood で書いたエージェントが、オリジナルの JADE のトピックを購読します。 */
class TopicSuite extends TopicTests(JadePlatform(), Joining.Split) {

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
class FullTopicSuite extends TopicTests(JadePlatform(), Joining.Full)

/** 同じことを、Blood のメインコンテナーにつないだ分割コンテナーで確かめます。 */
class MainSplitTopicSuite
    extends TopicTests(BloodPlatform(Joining.Split), Joining.Split)

abstract class TopicTests(start: => JadeDesk, joining: Joining)
    extends FunSuite {
  protected val topics: Map[String, String] = Map("JADE_TOPICS" -> "1")

  test("購読している間だけ、トピックのメッセージが届く") {
    Using.resource(start)(platform => {
      Using.resource(joining.probe(platform.port, "blood", topics))(_ => {
        platform.tell("blood", "topic subscribe news")
        assertEquals(platform.nextContent(), Some("done"))
        platform.tellTopic("news", "first")
        assertEquals(platform.nextContent(), Some("heard:first"))

        platform.tell("blood", "topic unsubscribe news")
        assertEquals(platform.nextContent(), Some("done"))
        platform.tellTopic("news", "second")
        assertEquals(platform.nextContent(seconds = 2), None)
      })
    })
  }

  test("別の FrontEnd のエージェントが送っても届く") {
    Using.resource(start)(platform => {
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
