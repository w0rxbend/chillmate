package com.worxbend.chillmate.platform.panel

import scala.scalajs.js.URIUtils.encodeURIComponent

private[panel] object PanelPaths:
  /** The largest page the API serves. */
  val PageSize: Int = 1000

  def hubs(token: Option[String]): String = "/v1/hubs" + query(paging(token))

  def sensors(hubName: String, token: Option[String]): String =
    s"/v1/hubs/${segment(hubName)}/sensors" + query(paging(token))

  def samples(sampleQuery: SampleQuery, token: Option[String]): String =
    val pairs = Vector(
      "metric" -> sampleQuery.metric,
      "interval_start" -> sampleQuery.interval.start,
      "interval_end" -> sampleQuery.interval.end,
    ) ++ paging(token)
    s"/v1/hubs/${segment(sampleQuery.hub)}/sensors/${segment(sampleQuery.sensor)}/samples${query(pairs)}"

  private def paging(token: Option[String]): Vector[(String, String)] =
    Vector("page_size" -> PageSize.toString) ++ token.toVector.map(value => "page_token" -> value)

  private def segment(name: String): String =
    val slash = name.lastIndexOf('/')
    val id = if slash < 0 then name else name.substring(slash + 1)
    encodeURIComponent(id)

  private def query(pairs: Vector[(String, String)]): String =
    pairs
      .map((key, value) => s"${encodeURIComponent(key)}=${encodeURIComponent(value)}")
      .mkString("?", "&", "")
