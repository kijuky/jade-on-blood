package io.github.kijuky.jade.blood

import jade.content.AgentAction
import jade.content.ContentManager
import jade.content.lang.sl.SLCodec
import jade.content.onto.basic.Result
import jade.core.ContainerID
import jade.domain.JADEAgentManagement.InstallMTP
import jade.domain.JADEAgentManagement.JADEManagementOntology
import jade.domain.JADEAgentManagement.UninstallMTP
import jade.lang.acl.ACLMessage

/** AMS に頼んで、コンテナー `container` の、ほかのプラットフォームへの口（MTP）を開け閉めします。頼み方は、JADE の RMA と同じです。 */
class Doors(desk: JadeDesk, container: String) {
  import Doors.Http

  private def ask(action: AgentAction): Either[String, ACLMessage] = {
    desk.askAms(action)
    val reply = desk.next().getOrElse(throw AssertionError("返事がありません"))
    Either.cond(
      reply.getPerformative == ACLMessage.INFORM,
      reply,
      reply.getContent
    )
  }

  /** 開いた口のアドレスか、断られたわけです。`address` を省くと、相手に任せます。 */
  def open(
      address: Option[String],
      className: String = Http
  ): Either[String, String] = {
    val install = InstallMTP()
    address.foreach(install.setAddress)
    install.setContainer(ContainerID(container, null))
    install.setClassName(className)
    ask(install).map(reply => {
      val manager = ContentManager()
      manager.registerLanguage(SLCodec())
      manager.registerOntology(JADEManagementOntology.getInstance)
      manager
        .extractContent(reply)
        .asInstanceOf[Result]
        .getValue
        .asInstanceOf[String]
    })
  }

  def close(address: String): Either[String, Unit] = {
    val uninstall = UninstallMTP()
    uninstall.setAddress(address)
    uninstall.setContainer(ContainerID(container, null))
    ask(uninstall).map(_ => ())
  }
}

object Doors {
  val Http = "jade.mtp.http.MessageTransportProtocol"
  val Iiop = "jade.mtp.iiop.MessageTransportProtocol"
}
