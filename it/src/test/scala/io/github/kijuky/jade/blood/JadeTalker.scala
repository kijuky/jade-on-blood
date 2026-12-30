package io.github.kijuky.jade.blood

import jade.core.AID
import jade.core.Agent
import jade.core.Runtime
import jade.core.messaging.TopicUtility
import jade.imtp.leap.Listening
import jade.lang.acl.ACLMessage
import jade.wrapper.AgentContainer

import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** この JVM で動かす JADE のコンテナーと、そこに居る、テストの話し相手のエージェント `tester`。 */
trait JadeTalker extends AutoCloseable {
  protected def container: AgentContainer

  private val heard = LinkedBlockingQueue[ACLMessage]()
  // これより前に渡した依頼は、捨てられる
  private val ready = CountDownLatch(1)
  private lazy val correspondent =
    container.createNewAgent(
      "tester",
      classOf[Correspondent].getName,
      Array[AnyRef](heard, ready)
    )

  // この JVM の最後のコンテナーまで終わると、後片づけをしているスレッドが入る
  private val cleaner = CompletableFuture[Thread]()

  /** コンテナーができたら、1 度だけ呼びます。 */
  protected def begin(): Unit = {
    correspondent.start()
    ready.await()
    Runtime.instance().invokeOnTermination(() => {
      val _ = cleaner.complete(Thread.currentThread)
    })
  }

  /** このコンテナーが参加している、プラットフォームの名前です。 */
  def platform: String = container.getPlatformName

  /** この JVM で作ったエージェントを動かします。 */
  def host(name: String, agent: Agent): Unit =
    container.acceptNewAgent(name, agent).start()

  /** 話し相手から送ります。 */
  def tell(message: ACLMessage): Unit =
    correspondent.putO2AObject(message, false)

  def tell(
      name: String,
      content: String,
      performative: Int = ACLMessage.REQUEST
  ): Unit = {
    val message = ACLMessage(performative)
    message.addReceiver(AID(name, AID.ISLOCALNAME))
    message.setContent(content)
    tell(message)
  }

  def tell(to: AID, content: String): Unit = {
    val message = ACLMessage(ACLMessage.REQUEST)
    message.addReceiver(to)
    message.setContent(content)
    tell(message)
  }

  /** `topic` を購読しているエージェントのすべてに送ります。 */
  def tellTopic(topic: String, content: String): Unit = {
    val message = ACLMessage(ACLMessage.INFORM)
    message.addReceiver(TopicUtility.createTopic(topic))
    message.setContent(content)
    tell(message)
  }

  /** 話し相手に次に届くメッセージです。 */
  def next(seconds: Long = 20): Option[ACLMessage] =
    Option(heard.poll(seconds, TimeUnit.SECONDS))

  def nextContent(seconds: Long = 20): Option[String] =
    next(seconds).map(_.getContent)

  /** コンテナーに、終わるように頼みます。 */
  protected def stop(): Unit

  /** 終わり切るのを待ちます。JADE は JVM ごとの状態を持つので、待たないと、次のテストのプラットフォームが起動に失敗します。
    *
    * ポートも閉じるまで待ちます。JADE は、終わってから 1 秒後にコマンドのエンドポイントを外すので、その前に次を起動すると、次のプラットフォームのエンドポイントが外れます。
    */
  override def close(): Unit = {
    if (!cleaner.isDone) {
      stop()
    }
    if (!cleaner.get(20, TimeUnit.SECONDS).join(Duration.ofSeconds(20))) {
      throw AssertionError("JADE が終わりません")
    }
    Iterator.continually(Listening.continues).take(100).takeWhile(identity)
      .foreach(_ => Thread.sleep(50))
  }
}
