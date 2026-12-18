package de.lhns.mqtt.monitoring

import de.lhns.mqtt.monitoring.Config.FilterConfig
import de.lhns.mqtt.monitoring.ExtendedGroupPattern.Replacement.{LiteralReplacement, PatternReplacement}
import org.log4s.{MDC, getLogger}

import scala.annotation.tailrec

object Routing {
  private val logger = getLogger

  case class Result(
                     exports: List[(FilterConfig, Map[Topic, Double])],
                     warnNothingSelected: Boolean
                   )

  /*
  Filters are tried in order. A filter with a matching plain pattern takes the whole message and
  ends routing. A filter whose matching patterns all have a json part only takes the value topics
  it selects that no earlier filter has claimed; later filters see the rest.
  Only filters that export at least one value are listed in `exports`.
  */
  def route(
             filters: List[FilterConfig],
             mqttTopic: Topic,
             payload: String
           ): Result = {
    @tailrec
    def loop(
              rest: List[FilterConfig],
              claimed: Set[Topic],
              exports: List[(FilterConfig, Map[Topic, Double])],
              matchedFilters: List[FilterConfig]
            ): Result =
      rest match {
        case Nil =>
          finish(claimed, exports, matchedFilters)

        case filter :: tail =>
          filter.valueSelector(mqttTopic) match {
            case None =>
              loop(tail, claimed, exports, matchedFilters)

            case Some(selector) =>
              var newlyClaimed = Set.empty[Topic]
              // claim on selection, even if the mapping fails afterwards
              val select: Topic => Boolean = valueTopic =>
                selector(valueTopic) && !claimed(valueTopic) && {
                  newlyClaimed += valueTopic
                  true
                }
              val values = Values.valuesFromString(
                string = payload,
                topic = mqttTopic,
                mapping = if (filter.discardOrDefault) _ => _ => None else mapValue(filter),
                select = select,
                enableArrays = filter.enableArraysOrDefault
              )
              val newExports =
                if (filter.discardOrDefault || values.isEmpty) exports
                else exports :+ (filter -> values)
              val newClaimed = claimed ++ newlyClaimed
              val newMatched = matchedFilters :+ filter
              if (filter.matchedPatterns(mqttTopic).exists(!_.hasJsonPattern))
                finish(newClaimed, newExports, newMatched)
              else
                loop(tail, newClaimed, newExports, newMatched)
          }
      }

    def finish(
                claimed: Set[Topic],
                exports: List[(FilterConfig, Map[Topic, Double])],
                matchedFilters: List[FilterConfig]
              ): Result =
      Result(
        exports = exports,
        warnNothingSelected =
          claimed.isEmpty &&
            matchedFilters.flatMap(_.matchedPatterns(mqttTopic)).exists(_.hasJsonPattern) &&
            matchedFilters.forall(!_.ignoreWarningsOrDefault)
      )

    loop(filters, Set.empty, List.empty, List.empty)
  }

  // A string value through the filter's first matching valueMapping; None if none matches or the result is no number.
  def mapValue(filter: FilterConfig)(topic: Topic)(string: String): Option[Double] = {
    MDC("topic") = topic.toString
    filter.valueMappingsOrDefault.collectFirst(Function.unlift { (pattern, replacement) =>
      val matcher = pattern.pattern.matcher(string)
      Option.when(matcher.matches())(replacement match {
        case PatternReplacement(patternReplacement) => matcher.replaceFirst(patternReplacement)
        case LiteralReplacement(literalReplacement) => literalReplacement
      })
    }) match {
      case None =>
        if (!filter.ignoreWarningsOrDefault)
          logger.warn(s"no mapping defined for mqtt message: $string")
        None
      case Some(mappedString) =>
        val value = mappedString.toDoubleOption
        if (value.isEmpty)
          logger.error(s"mapped value is not a double: $mappedString")
        value
    }
  }

  // The filter's static labels plus the named groups of its first labelMatcher that matches the value topic.
  def labels(filter: FilterConfig, topic: Topic): Map[String, String] =
    filter.labelsOrDefault ++
      filter.labelMatchersOrDefault.collectFirst(Function.unlift { pattern =>
        val matcher = pattern.pattern.matcher(topic.toString)
        Option.when(matcher.matches())(pattern.namedGroupMatches(matcher))
      }).getOrElse(Map.empty)
}
