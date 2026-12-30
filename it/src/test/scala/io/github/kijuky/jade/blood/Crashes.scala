package io.github.kijuky.jade.blood

import jade.core.AID
import munit.Assertions

import java.nio.file.Files
import java.nio.file.Path
import scala.annotation.tailrec

/** 決めた時に止まる Blood のホストを並べ、同じことをさせてから、すべて強制終了し、起動し直します。
  *
  * ホストごとに、`counter` のエージェントを 1 つ受け持ちます。どの時に止まっても、そのエージェントは 1 つだけで、続きから動きます。
  *
  * @param from 受け入れるプラットフォームです
  */
class Crashes(desk: JadeDesk, port: Int, module: Path, from: Seq[String])
    extends Assertions {
  import Crashes.*

  /** @param starting エージェントを、このホストで起動するか
    * @param names 1 つのエージェントに送れる名前のすべてです
    * @param go そのホストの受け入れエージェントの名前から、エージェントに頼む移動を作ります
    * @param prepare ホストの用意ができてから、エージェントごとに 1 度呼びます
    */
  def run(starting: Boolean)(
      names: String => Seq[AID],
      go: String => String,
      prepare: String => Unit = _ => ()
  ): Unit = {
    val plans =
      for {
        moment <- Seq("before", "after")
        n <- 1 to Most
      } yield Plan(s"$moment-$n", s"STICK_${moment.toUpperCase}" -> n.toString)
    val before = plans.map(plan => plan -> start(plan, starting)(plan.stick))
    try {
      plans.foreach(plan => prepare(plan.agent))
      hear(seconds = 1)
      val home = plans.map(plan => plan -> names(plan.agent).head)
      home.foreach((_, to) => desk.tell(to, "add"))
      val counted = hear(seconds = 2)
      home.foreach((plan, to) => desk.tell(to, go(plan.dock)))
      def settled(heard: Seq[(String, String)]) =
        before.forall((plan, program) => {
          program.isStuck || heard.contains(plan.agent -> "arrived 1")
        })
      val moved = {
        // 止まったホストへの配送を待たされるので、JADE の側は遅れることがある
        val heard =
          Iterator.iterate(Seq.empty[(String, String)])(_ ++ hear(seconds = 1))
        heard.take(20).find(settled).getOrElse(Nil) ++ hear(seconds = 2)
      }
      val stuck = before.filter(_._2.isStuck).map(_._1)
      println(s"stuck: ${stuck.map(_.name).mkString(" ")}")
      // 残すことの、すべてを試した
      val passed = plans.filterNot(stuck.contains)
      assertEquals(passed.map(_.name).filter(_.endsWith(s"-$Most")).size, 2)
      assert(settled(moved), moved)
      assert(stuck.nonEmpty)
      before.foreach(_._2.crash())
      def last(plan: Plan) = counts(plan, counted).lastOption
      // 1 度でも答えていれば、残っているか、移り終えている
      val after =
        plans.map(plan => start(plan, starting && last(plan).isEmpty)())
      try {
        val answers =
          (1 to 5).flatMap(_ => {
            plans.flatMap(plan => names(plan.agent)).foreach(
              desk.tell(_, "add")
            )
            hear(seconds = 1)
          }) ++ hear(seconds = 3)
        plans.foreach(plan => {
          alone(plan.name, last(plan), counts(plan, answers))
        })
      } finally after.foreach(_.close())
    } finally before.foreach(_._2.close())
  }

  private def counts(plan: Plan, heard: Seq[(String, String)]): Seq[Int] =
    heard.collect({ case (plan.agent, s"count $n") => n.toInt })

  /** 続きの数を答えます。2 つ動いていれば、同じ数が 2 度返ります。止まる直前に頼んだものは、届いていないか、答えだけがなくなっています。 */
  private def alone(name: String, last: Option[Int], counts: Seq[Int]) = {
    assert(counts.nonEmpty, s"$name: lost")
    val first = last.getOrElse(0) + 1
    val starts = if (last.isEmpty) Seq(first, first + 1) else Seq(first)
    assert(starts.contains(counts.head), s"$name: $last, then $counts")
    assertEquals(counts, counts.indices.map(counts.head + _), name)
  }

  /** 用意ができるか、止まるまで待ちます。同時に参加すると、JADE は、2 つのコンテナーに同じ名前を付けることがあるので、1 つずつ起動します。 */
  private def start(plan: Plan, starting: Boolean)(
      stick: (String, String)*
  ): Program = {
    val environment =
      Map(
        "JADE_LISTEN" -> JadePlatform.freePort().toString,
        "WASM_ANSWER_MS" -> "3000",
        "WASM_RESEND_MS" -> "300",
        "WASM_DOCK" -> plan.dock,
        "WASM_STORE" -> plan.store.toString
      ) ++ stick
    val name = if (starting) plan.agent else "-"
    val program =
      Program.exampleIn(environment)(
        "crash_host",
        port,
        name,
        module.toString +: from*
      )
    await(program)
    program
  }

  /** 決めた時間の間に届いたものと、その送り主の名前です。 */
  private def hear(seconds: Int): Seq[(String, String)] = {
    Thread.sleep(seconds * 1000L)
    Iterator
      .continually(desk.next(seconds = 0))
      .takeWhile(_.nonEmpty)
      .flatten
      .map(m => (m.getSender.getLocalName, m.getContent))
      .toSeq
  }
}

object Crashes {

  /** 移動の片方で残す回数より、多い数です。 */
  private val Most = 8

  private final case class Plan(name: String, stick: (String, String)) {
    val agent: String = s"counter-$name"
    val dock: String = s"dock-$name"
    val store: Path = Files.createTempDirectory(name)
  }

  extension (program: Program)
    private def isStuck: Boolean = program.output.exists(_.endsWith("stuck"))

  @tailrec
  private def await(program: Program): Unit =
    if (!program.isStuck && !program.output.exists(_.contains("ready on "))) {
      if (program.exitCode(seconds = 0).nonEmpty) {
        throw AssertionError("ホストが終わりました")
      }
      Thread.sleep(10)
      await(program)
    }
}
