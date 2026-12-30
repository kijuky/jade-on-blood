package jade.imtp.leap

/** この JVM の JADE が、前のプラットフォームのポートをまだ閉じていないかどうかです。
  *
  * 終わってから 1 秒ほど閉じません。その間は、別の名前のプラットフォームを起動できません。同じパッケージからしか確かめられません。
  */
object Listening {
  def continues: Boolean = {
    val anyName = Option.empty[String].orNull
    !CommandDispatcher.getDispatcher(anyName).getLocalURLs.isEmpty
  }
}
