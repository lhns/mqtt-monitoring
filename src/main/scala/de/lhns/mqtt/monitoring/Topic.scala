package de.lhns.mqtt.monitoring

case class Topic(segments: List[String]) {
  infix def /(segment: String) = copy(segments = segments :+ segment)

  override lazy val toString: String = segments.mkString("/")
}

object Topic {
  def fromString(topic: String): Topic = Topic(topic.split("/", -1).toList)
}
