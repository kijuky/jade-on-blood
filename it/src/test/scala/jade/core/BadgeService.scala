package jade.core

/** メインコンテナーに参加するときに、起動の引数 `owner` のユーザーとして名乗ります。JADE-S の認証のサービスと同じ、値の渡し方です。 */
class BadgeService extends BaseService {
  override def getName: String = "jade.core.Badge"

  override def init(container: AgentContainer, profile: Profile): Unit = {
    super.init(container, profile)
    val Array(user, password) =
      profile.getParameter(Profile.OWNER, "").split(":", 2)
    val descriptor =
      container.asInstanceOf[AgentContainerImpl].getNodeDescriptor
    descriptor.setUsername(user)
    descriptor.setPassword(password.getBytes("UTF-8"))
  }
}
