package io.github.kijuky.jade.blood

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import scala.annotation.tailrec
import scala.io.Codec
import scala.io.Source
import scala.jdk.CollectionConverters.*

/** 別のプロセスで動かすプログラムと、その出力。 */
class Program(command: Seq[String], environment: Map[String, String])
    extends AutoCloseable {
  private val lines = LinkedBlockingQueue[String]()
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
          lines.put(line)
        })
    })

  /** `text` を含む行が出るまで待ちます。それより前の行は捨てます。 */
  @tailrec
  final def await(text: String, seconds: Long = 20): Unit =
    Option(lines.poll(seconds, TimeUnit.SECONDS)) match {
      case Some(line) if line.contains(text) => ()
      case Some(_)                           => await(text, seconds)
      case None => throw AssertionError(s"出力がありません: $text")
    }

  /** 終わるのを待って、終了コードを返します。 */
  def exitCode(seconds: Long = 20): Option[Int] =
    Option.when(process.waitFor(seconds, TimeUnit.SECONDS))(process.exitValue())

  /** 後片づけをさせずに止めます。 */
  def crash(): Unit = {
    process.destroyForcibly()
    process.waitFor()
  }

  override def close(): Unit = crash()
}

object Program {

  /** Blood で書いた、`echo:` を付けて返すエージェント。登録が済むまで待ちます。 */
  def echo(
      port: Int,
      name: String,
      environment: Map[String, String] = Map.empty
  ): Program = {
    val program = startEcho(port, name, environment)
    program.await(s"registered $name@")
    program
  }

  def startEcho(
      port: Int,
      name: String,
      environment: Map[String, String] = Map.empty
  ): Program =
    blood("echo", port, name, environment)

  /** Blood で書いた、依頼のとおりに動くエージェント。登録が済むまで待ちます。 */
  def probe(
      port: Int,
      name: String,
      environment: Map[String, String] = Map.empty
  ): Program = {
    val program = blood("probe", port, name, environment)
    program.await(s"registered $name@")
    program
  }

  private def blood(
      program: String,
      port: Int,
      name: String,
      environment: Map[String, String]
  ): Program =
    Program(
      Seq(
        s"${System.getProperty("blood.build")}/$program",
        "127.0.0.1",
        port.toString,
        name
      ),
      Map("JADE_RETRY_MS" -> "300") ++ environment
    )

  /** `to` に `content` を送り続ける [[Asker]] のいる JADE を、別の JVM で動かします。 */
  def asker(port: Int, to: String, content: String): Program =
    jade(port, s"asker:${classOf[Asker].getName}($to,$content)")

  /** `jade.Boot` を、別の JVM で動かします。 */
  private def jade(port: Int, agents: String): Program =
    Program(
      Seq(
        s"${System.getProperty("java.home")}/bin/java",
        "-cp",
        System.getProperty("jade.classpath"),
        "jade.Boot"
      ) ++ JadePlatform.options(port) ++ Seq("-agents", agents),
      Map.empty
    )
}
