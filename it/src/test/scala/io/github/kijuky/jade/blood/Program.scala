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
      // OpenSSL の要るものは、分けてある
      blood(
        if (environment.contains("JADE_HTTPS_OWN")) "probe_https" else "probe",
        port,
        name
      ),
      Map("JADE_RETRY_MS" -> "300") ++ environment
    )

  /** サンプルの実行ファイルです。 */
  def example(
      program: String,
      port: Int,
      name: String,
      more: String*
  ): Program =
    exampleIn(Map.empty)(program, port, name, more*)

  def exampleIn(environment: Map[String, String])(
      program: String,
      port: Int,
      name: String,
      more: String*
  ): Program =
    Program(blood(program, port, name) ++ more, environment)

  private def blood(program: String, port: Int, name: String): Seq[String] =
    Seq(
      s"${System.getProperty("blood.build")}/$program",
      "127.0.0.1",
      port.toString,
      name
    )

  /** ほかのプラットフォームともやり取りする JADE を、別の JVM で動かします。起動が済むまで待ちます。 */
  def platform(port: Int, outside: Outside): Program = {
    val program = boot(Nil, JadeOptions.main(port, Some(outside)))
    program.await("Main-Container@127.0.0.1 is ready")
    program
  }

  /** `to` に `content` を送り続ける [[Asker]] のいる JADE を、別の JVM で動かします。 */
  def asker(port: Int, to: String, content: String): Program =
    asker(port, to, content, Nil, Nil)

  /** [[asker]] と同じ JADE に、`keys` の鍵を持たせ、`port` に TLS で待ち受けさせます。`keys` が相手の証明書を求めるなら、`BEManagementService` のポートになります。 */
  def secureAsker(
      port: Int,
      to: String,
      content: String,
      keys: KeyStore
  ): Program =
    asker(
      if (keys.needsVisitor) JadePlatform.freePort() else port,
      to,
      content,
      keys.properties.map((name, value) => s"-D$name=$value").toSeq,
      if (keys.needsVisitor) JadeOptions.restful(port, needsVisitor = true)
      else JadeOptions.secure(port)
    )

  /** 別の JVM の、JADE の通常のコンテナーです。[[asker]] と同じエージェントが動きます。 */
  def peer(port: Int, to: String, content: String): Program =
    boot(Nil, JadeOptions.guest(port) ++ agents(to, content))

  /** 別の JVM の、JADE の分割コンテナーです。[[asker]] と同じエージェントが動きます。 */
  def micro(port: Int, to: String, content: String): Program =
    micro(port, agents(to, content).last, None)

  /** 別の JVM の、JADE の分割コンテナーです。`agents` は `名前:クラス(引数);…` の並び、`owner` は `ユーザー名:パスワード` です。 */
  def micro(
      port: Int,
      agents: String,
      owner: Option[String] = None
  ): Program =
    java(
      Nil,
      "jade.MicroBoot",
      Seq("-host", "127.0.0.1", "-port", port.toString) ++
        owner.toSeq.flatMap(Seq("-owner", _)) :+ agents
    )

  private val replication =
    Seq("Main", "Address").zip(Seq("Replication", "Notification")).map(
      (what, how) => s"jade.core.replication.$what${how}Service"
    )

  private def withReplication(options: Seq[String]): Seq[String] =
    options.map(option => {
      if (option.contains("Service;")) (option +: replication).mkString(";")
      else option
    })

  /** バックアップを持てるメインコンテナーです。 */
  def replicated(port: Int): Program =
    boot(Nil, withReplication(JadeOptions.main(port)))

  /** `main` のバックアップのメインコンテナーです。[[asker]] と同じエージェントが動きます。 */
  def backup(port: Int, main: Int, to: String, content: String): Program =
    boot(
      Nil,
      withReplication(JadeOptions.main(main)) ++
        Seq("-backupmain", "-local-port", port.toString) ++ agents(to, content)
    )

  private def agents(to: String, content: String): Seq[String] =
    Seq("-agents", s"asker:${classOf[Asker].getName}($to,$content)")

  private def asker(
      port: Int,
      to: String,
      content: String,
      javaOptions: Seq[String],
      jadeOptions: Seq[String]
  ): Program =
    boot(
      javaOptions,
      JadeOptions.main(port) ++ jadeOptions ++ agents(to, content)
    )

  private[blood] def boot(
      javaOptions: Seq[String],
      options: Seq[String]
  ): Program =
    java(javaOptions, "jade.Boot", options)

  private def java(
      javaOptions: Seq[String],
      mainClass: String,
      options: Seq[String]
  ): Program = {
    val java = s"${System.getProperty("java.home")}/bin/java"
    val classpath = System.getProperty("jade.classpath")
    Program(
      (java +: javaOptions) ++ Seq(
        Outside.Exports,
        "-cp",
        classpath,
        mainClass
      ) ++ options,
      Map.empty
    )
  }
}
