package de.lhns.mqtt.monitoring

import io.opentelemetry.api.common.Attributes
import io.opentelemetry.sdk.autoconfigure.AutoConfiguredOpenTelemetrySdk
import org.log4s.{MDC, getLogger}
import ox.*

object Main extends OxApp {
  private val logger = getLogger

  private def attributes(labels: Iterable[(String, String)]): Attributes =
    labels.foldLeft(Attributes.builder())((builder, label) => builder.put(label._1, label._2)).build()

  def run(args: Vector[String])(using Ox): ExitCode = {
    logger.info("loading config")
    val config = Config.fromEnv
    logger.info("loaded config")

    config.maxCardinality.foreach(cardinality => System.setProperty("otel.java.metrics.cardinality.limit", cardinality.toString))
    config.exportInterval.foreach(interval => System.setProperty("otel.metric.export.interval", s"${interval.toMillis}ms"))

    val meter = useInScope(AutoConfiguredOpenTelemetrySdk.initialize().getOpenTelemetrySdk)(_.shutdown())
      .getMeter(getClass.getName)

    val mqtt = Mqtt(config)

    // 0 while the client is disconnected or reconnecting
    useInScope(
      meter.gaugeBuilder("mqtt.connected").ofLongs().buildWithCallback(_.record(if (mqtt.isConnected) 1 else 0))
    )(_.close())

    // Unix time of the last live message each filter exported a value from
    val lastMessageGauge = meter.gaugeBuilder("mqtt.last_message_timestamp_seconds").build()

    val gauges = config.filters.map(_.metricNameOrDefault).distinct.map(name => name -> meter.gaugeBuilder(name).build()).toMap

    mqtt.connect(config.filters.flatMap(_.topics).map(_.stripJsonPattern.toString).distinct)

    logger.info("listening for mqtt messages")

    forever {
      val message = mqtt.receive()

      // don't leak metric/label entries from the previous message
      MDC.clear()
      MDC("topic") = message.topic.toString

      val result = Routing.route(config.filters, message.topic, message.payload)

      for ((filter, values) <- result.exports; (topic, value) <- values) {
        val labels = Routing.labels(filter, topic)
        MDC.clear()
        MDC("topic") = topic.toString
        MDC("metric") = filter.metricNameOrDefault
        MDC.addAll(labels.map((k, v) => s"label.$k" -> v))
        logger.debug(s"parsed value: $value")
        val topicLabel = Option.when(filter.topicLabelOrDefault)("mqtt.topic" -> topic.toString)
        gauges(filter.metricNameOrDefault).set(value, attributes(topicLabel ++ labels))
      }

      // Retained messages are replayed on every (re)subscribe; they say nothing about the feed being alive.
      if (!message.retained) {
        val now = System.currentTimeMillis() / 1000.0
        result.exports.foreach((filter, _) =>
          lastMessageGauge.set(now, attributes(("metric" -> filter.metricNameOrDefault) +: filter.labelsOrDefault.toList))
        )
      }

      if (result.warnNothingSelected) {
        MDC.clear()
        MDC("topic") = message.topic.toString
        logger.warn("no value selected by json pattern for mqtt message")
      }
    }
  }
}
