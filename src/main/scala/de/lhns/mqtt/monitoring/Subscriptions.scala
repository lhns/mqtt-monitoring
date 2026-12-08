package de.lhns.mqtt.monitoring

import com.hivemq.client.mqtt.mqtt3.message.subscribe.Mqtt3Subscribe

object Subscriptions {
  def subscribe(topics: Seq[String]): Mqtt3Subscribe = {
    require(topics.nonEmpty, "at least one topic is required")
    topics.tail.foldLeft(
      Mqtt3Subscribe.builder().addSubscription().topicFilter(topics.head).applySubscription()
    )((builder, topic) => builder.addSubscription().topicFilter(topic).applySubscription()).build()
  }
}
