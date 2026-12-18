package de.lhns.mqtt.monitoring

import com.hivemq.client.mqtt.lifecycle.MqttDisconnectSource
import com.hivemq.client.mqtt.mqtt3.Mqtt3BlockingClient
import com.hivemq.client.mqtt.mqtt3.message.subscribe.{Mqtt3Subscribe, Mqtt3Subscription}
import com.hivemq.client.mqtt.{MqttClient, MqttGlobalPublishFilter}
import de.lhns.mqtt.monitoring.Mqtt.Message
import org.log4s.getLogger
import ox.*

import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.TimeUnit
import scala.jdk.CollectionConverters.*

class Mqtt private(client: Mqtt3BlockingClient, publishes: Mqtt3BlockingClient.Mqtt3Publishes) {
  def isConnected: Boolean = client.getState.isConnected

  // Connects, retrying until the server is reachable, and subscribes; disconnects at scope end.
  def connect(topics: List[String])(using Ox): Unit = {
    Mqtt.logger.info("connecting to mqtt server")
    useInScope(client.connect()) { _ =>
      Mqtt.logger.info("disconnecting from mqtt server")
      client.disconnect()
      Mqtt.logger.info("disconnected from mqtt server")
    }
    Mqtt.logger.info("connected to mqtt server")

    // No unsubscribe: the session is clean, so the disconnect drops the subscriptions.
    if (topics.nonEmpty) {
      Mqtt.logger.info(s"subscribing to mqtt topics: ${topics.mkString(", ")}")
      client.subscribe(Mqtt3Subscribe.builder()
        .addSubscriptions(topics.map(Mqtt3Subscription.builder().topicFilter(_).build()).asJava)
        .build())
      Mqtt.logger.info("subscribed to mqtt topics")
    }
  }

  def receive(): Message = {
    val publish = publishes.receive()
    Message(
      topic = Topic(publish.getTopic.getLevels.asScala.toList),
      payload = new String(publish.getPayloadAsBytes, StandardCharsets.UTF_8),
      retained = publish.isRetain
    )
  }
}

object Mqtt {
  private val logger = getLogger

  case class Message(topic: Topic, payload: String, retained: Boolean)

  // Builds the client without connecting, so its state can be observed while the first connect retries.
  def apply(config: Config)(using Ox): Mqtt = {
    val client = MqttClient.builder()
      .useMqttVersion3()
      .identifier(s"mqtt-monitoring-${UUID.randomUUID()}")
      .serverHost(config.server.host.toString)
      .serverPort(config.server.port.value)
      // Credentials belong on the client, not on connectWith(): HiveMQ builds the CONNECT of an
      // automatic reconnect from the client's defaults, so auth set per connect is lost.
      .simpleAuth()
      .username(config.username)
      .password(config.password.getBytes(StandardCharsets.UTF_8))
      .applySimpleAuth()
      // HiveMQ resubscribes after a reconnect (resubscribeIfSessionExpired, on by default).
      .automaticReconnect()
      .initialDelay(1, TimeUnit.SECONDS)
      .maxDelay(30, TimeUnit.SECONDS)
      .applyAutomaticReconnect()
      // Our own disconnect at shutdown is logged where it is made.
      .addDisconnectedListener(context =>
        if (context.getSource != MqttDisconnectSource.USER)
          logger.warn(context.getCause)(s"disconnected from mqtt server (${context.getSource}), reconnecting: ${context.getReconnector.isReconnect}")
      )
      .buildBlocking()

    // Registered before connecting: retained messages arrive right at subscribe.
    new Mqtt(client, useCloseableInScope(client.publishes(MqttGlobalPublishFilter.SUBSCRIBED)))
  }
}
