package de.lhns.mqtt.monitoring

import com.hivemq.client.mqtt.MqttClient
import com.hivemq.client.mqtt.lifecycle.MqttDisconnectSource
import com.hivemq.client.mqtt.mqtt3.Mqtt3BlockingClient
import org.log4s.getLogger

import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.TimeUnit

object Mqtt {
  private val logger = getLogger

  def client(config: Config): Mqtt3BlockingClient =
    MqttClient.builder()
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
}
