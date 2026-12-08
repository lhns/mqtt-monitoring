package de.lhns.mqtt.monitoring

import scala.jdk.CollectionConverters.*

class SubscriptionsSuite extends munit.FunSuite {
  test("subscribes to every topic in a single message") {
    val subscribe = Subscriptions.subscribe(Seq("a/b", "c/+/d"))
    assertEquals(subscribe.getSubscriptions.asScala.map(_.getTopicFilter.toString).toList, List("a/b", "c/+/d"))
  }
}
