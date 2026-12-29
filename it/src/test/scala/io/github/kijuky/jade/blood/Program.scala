package io.github.kijuky.jade.blood

import java.time.Clock
import java.time.Duration
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import scala.annotation.tailrec
import scala.io.Codec
import scala.io.Source
import scala.jdk.CollectionConverters.*

/** 別のプロセスで動かすプログラムと、その出力。 */
class Program(command: Seq[String], environment: Map[String, String])
    extends AutoCloseable {
  private val clock = Clock.systemUTC()
  private val lines = LinkedBlockingQueue[String]()
  private val history = ConcurrentLinkedQueue[String]()
  private val process = {
    val builder = ProcessBuilder(command*).redirectErrorStream(true)
    builder.environment().putAll(environment.asJava)
    builder.start()
  }
  Thread
    .ofVirtual()
    .start(() => {
      Source
        .fromInputStream(process.getInputStream)(using Codec.UTF8)
        .getLines()
        .foreach(line => {
          println(s"[${command.head.split('/').last}] $line")
          history.add(line)
          lines.put(line)
        })
    })

  /** `text` を含む行が出るまで、長くても `seconds` 秒だけ待ちます。それより前の行は捨てます。 */
  def await(text: String, seconds: Long = 20): Unit = {
    val deadline = clock.instant().plusSeconds(seconds)

    @tailrec
    def loop(): Unit = {
      val left = Duration.between(clock.instant(), deadline)
      Option(lines.poll(left.toMillis, TimeUnit.MILLISECONDS)) match {
        case Some(line) if line.contains(text) => ()
        case Some(_)                           => loop()
        case None => throw AssertionError(s"出力がありません: $text")
      }
    }
    loop()
  }

  /** これまでに出た行です。 */
  def output: Seq[String] = history.asScala.toSeq

  /** 終わるのを待って、終了コードを返します。 */
  def exitCode(seconds: Long = 20): Option[Int] =
    Option.when(process.waitFor(seconds, TimeUnit.SECONDS))(process.exitValue())

  /** 後片づけをさせずに止めます。 */
  def crash(): Unit = {
    process.destroyForcibly()
    process.waitFor()
  }

  /** 落とさずに止めます。接続は残り、相手からは、返事が遅いだけに見えます。 */
  def freeze(): Unit = signal("STOP")

  def thaw(): Unit = signal("CONT")

  private def signal(name: String): Unit = {
    val _ =
      ProcessBuilder("kill", s"-$name", process.pid.toString)
        .start()
        .waitFor()
  }

  override def close(): Unit = crash()
}

object Program {

  /** Blood で書いた、依頼のとおりに動くエージェント。登録が済むまで待ちます。 */
  def probe(
      port: Int,
      name: String,
      environment: Map[String, String] = Map.empty
  ): Program = {
    val program = startProbe(port, name, environment)
    program.await(s"registered $name@")
    program
  }

  def startProbe(
      port: Int,
      name: String,
      environment: Map[String, String] = Map.empty
  ): Program =
    Program(
      blood("probe", port, name),
      Map("JADE_RETRY_MS" -> "300") ++ environment
    )

  /** 見本の実行ファイルです。 */
  def example(
      program: String,
      port: Int,
      name: String,
      more: String*
  ): Program =
    Program(blood(program, port, name) ++ more, Map.empty)

  private def blood(program: String, port: Int, name: String): Seq[String] =
    Seq(
      s"${System.getProperty("blood.build")}/$program",
      "127.0.0.1",
      port.toString,
      name
    )

  /** `to` に `content` を送り続ける [[Asker]] のいる JADE を、別の JVM で動かします。 */
  def asker(port: Int, to: String, content: String): Program =
    asker(port, to, content, Nil, Nil)

  /** [[asker]] と同じ JADE に、`keys` の鍵を持たせ、TLS で待ち受けさせます。 */
  def secureAsker(
      port: Int,
      to: String,
      content: String,
      keys: KeyStore
  ): Program =
    asker(
      port,
      to,
      content,
      keys.properties.map((name, value) => s"-D$name=$value").toSeq,
      JadePlatform.secure(port)
    )

  private def asker(
      port: Int,
      to: String,
      content: String,
      javaOptions: Seq[String],
      jadeOptions: Seq[String]
  ): Program = {
    val java = s"${System.getProperty("java.home")}/bin/java"
    val classpath = System.getProperty("jade.classpath")
    val agent = s"asker:${classOf[Asker].getName}($to,$content)"
    Program(
      java +: javaOptions
        :++ Seq("-cp", classpath, "jade.Boot")
        :++ JadePlatform.options(port)
        :++ jadeOptions
        :++ Seq("-agents", agent),
      Map.empty
    )
  }
}
