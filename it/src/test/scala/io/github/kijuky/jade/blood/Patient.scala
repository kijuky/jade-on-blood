package io.github.kijuky.jade.blood

import jade.core.messaging.PersistentDeliveryFilter
import jade.lang.acl.ACLMessage

/** 届かないメッセージを、JADE の `PersistentDeliveryService` に、いつまでも残させます。 */
class Patient extends PersistentDeliveryFilter {
  override def delayBeforeExpiration(message: ACLMessage): Long =
    PersistentDeliveryFilter.NEVER
}

object Patient {

  /** `options` のサービスに、`PersistentDeliveryService` を足します。`filter` なら、残す側にもなります。 */
  def options(options: Seq[String], filter: Boolean): Seq[String] =
    options.map(option => {
      if (option.contains("Service;"))
        s"$option;jade.core.messaging.PersistentDeliveryService"
      else option
    }) ++ (if (filter)
             Seq("-persistent-delivery-filter", classOf[Patient].getName)
           else Nil)
}
