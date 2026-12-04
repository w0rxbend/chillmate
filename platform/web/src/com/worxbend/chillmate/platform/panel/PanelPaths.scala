package com.worxbend.chillmate.platform.panel

import scala.scalajs.js.URIUtils.encodeURIComponent

private[panel] object PanelPaths:
  def hubs(token: Option[String]): String = "/v1/hubs" + page(token)

  def sensors(hubName: String, token: Option[String]): String =
    s"/v1/hubs/${segment(hubName)}/sensors" + page(token)

  def sensor(hubName: String, sensorName: String): String =
    s"/v1/hubs/${segment(hubName)}/sensors/${segment(sensorName)}"

  def samples(sampleQuery: SampleQuery, token: Option[String]): String =
    val pairs = Vector(
      "metric" -> sampleQuery.metric,
      "interval_start" -> sampleQuery.interval.start,
      "interval_end" -> sampleQuery.interval.end
    ) ++ token.toVector.map(value => "page_token" -> value)
    s"${sensor(sampleQuery.hub, sampleQuery.sensor)}/samples${query(pairs)}"

  private def segment(name: String): String =
    val slash = name.lastIndexOf('/')
    val id = if slash < 0 then name else name.substring(slash + 1)
    encodeURIComponent(id)

  private def page(token: Option[String]): String =
    token match
      case None        => ""
      case Some(value) => query(Vector("page_token" -> value))

  private def query(pairs: Vector[(String, String)]): String =
    pairs
      .map((key, value) => s"${encodeURIComponent(key)}=${encodeURIComponent(value)}")
      .mkString("?", "&", "")
