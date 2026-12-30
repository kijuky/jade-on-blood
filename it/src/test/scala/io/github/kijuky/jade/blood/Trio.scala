package io.github.kijuky.jade.blood

import scala.annotation.tailrec

/** リーダー 1 つとレプリカ 2 つで動く、日記のエージェント `blood`。 */
class Trio(platform: JadePlatform, environment: Map[String, String] = Map.empty)
    extends AutoCloseable {
  private val ports = Seq.fill(3)(JadePlatform.freePort())
  private var members = ports.indices.map(start)
  await("the standby has seq")

  private def start(i: Int): Program = {
    val others = ports.patch(i, Nil, 1)
    val words =
      (ports(i) +: others).map(_.toString) ++ Option.when(i == 0)("first")
    Program.startProbe(
      platform.port,
      "blood",
      environment + ("JADE_TWIN" -> words.mkString(" "))
    )
  }

  /** どれかが `text` を含む行を出すまで待ちます。 */
  private def await(text: String): Unit = {
    val _ =
      poll(Option.when(members.exists(_.output.exists(_.contains(text))))(()))
  }

  @tailrec
  private def poll[A](found: => Option[A], left: Int = 400): A =
    found match {
      case Some(a)           => a
      case None if left == 0 => throw AssertionError("時間切れです")
      case None              =>
        Thread.sleep(50)
        poll(found, left - 1)
    }

  /** `epoch` 以上の番号でリーダーになったものの位置です。いなければ待ちます。 */
  def leader(epoch: Int): Int =
    poll({
      val epochs =
        members.map(
          _.output
            .collect({ case s"${_}leading blood, epoch $n, seq ${_}" =>
              n.toInt
            })
            .maxOption
            .getOrElse(0)
        )
      Option.when(epochs.max >= epoch)(epochs.indexOf(epochs.max))
    })

  def apply(i: Int): Program = members(i)

  /** `i` 番目を落とします。 */
  def crash(i: Int): Unit = members(i).crash()

  /** `i` 番目を、状態を持たないまま動かし直し、レプリカになるまで待ちます。 */
  def restart(i: Int): Unit = {
    members = members.updated(i, start(i))
    members(i).await("now a standby")
  }

  /** `i` 番目を動かし直します。 */
  def begin(i: Int): Unit = members = members.updated(i, start(i))

  override def close(): Unit = members.foreach(_.close())
}
