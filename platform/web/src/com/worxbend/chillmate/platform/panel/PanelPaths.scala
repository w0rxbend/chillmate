package com.worxbend.chillmate.platform.panel

import scala.annotation.tailrec
import scala.scalajs.js.URIUtils.encodeURIComponent

private[panel] object PanelPaths:
  /** The largest page the API serves. */
  val PageSize: Int = 1000
  private val ReplacementChar: Char = '\uFFFD'

  def hubs(token: Option[String]): String = "/v1/hubs" + query(paging(token))

  def sensors(hubName: String, token: Option[String]): String =
    s"/v1/hubs/${segment(hubName)}/sensors" + query(paging(token))

  def samples(sampleQuery: SampleQuery, token: Option[String]): String =
    val pairs = Vector(
      "metric" -> sampleQuery.gauge.metric,
      "interval_start" -> sampleQuery.interval.start,
      "interval_end" -> sampleQuery.interval.end,
    ) ++ paging(token)
    s"/v1/hubs/${segment(sampleQuery.hub)}/sensors/${segment(sampleQuery.sensor.value)}/samples${query(pairs)}"

  private def paging(token: Option[String]): Vector[(String, String)] =
    Vector("page_size" -> PageSize.toString) ++ token.toVector.map(value => "page_token" -> value)

  private def segment(name: String): String =
    val raw = Option(name).getOrElse("")
    val slash = raw.lastIndexOf('/')
    val id = if slash < 0 then raw else raw.substring(slash + 1)
    // Percent-encode RFC 3986 dot-segments so wire names cannot trigger path traversal.
    id match
      case "."  => "%2E"
      case ".." => "%2E%2E"
      case _    => encodeComponent(id)

  private def query(pairs: Vector[(String, String)]): String =
    pairs
      .map((key, value) => s"${encodeComponent(key)}=${encodeComponent(value)}")
      .mkString("?", "&", "")

  private def encodeComponent(raw: String): String =
    encodeURIComponent(sanitizeSurrogates(raw))

  /** Replaces unpaired UTF-16 surrogates with U+FFFD so encodeURIComponent cannot throw URIError. */
  private[panel] def sanitizeSurrogates(raw: String): String =
    if raw == null then ""
    else
      val firstUnpaired = firstUnpairedSurrogate(raw, 0)
      if firstUnpaired < 0 then raw
      else replaceUnpairedSurrogates(raw, firstUnpaired)

  @tailrec
  private def firstUnpairedSurrogate(raw: String, index: Int): Int =
    if index >= raw.length then -1
    else
      val ch = raw.charAt(index)
      if isPairedHighSurrogate(raw, index, ch) then firstUnpairedSurrogate(raw, index + 2)
      else if Character.isSurrogate(ch) then index
      else firstUnpairedSurrogate(raw, index + 1)

  private def isPairedHighSurrogate(raw: String, index: Int, ch: Char): Boolean =
    Character.isHighSurrogate(ch) && index + 1 < raw.length && Character.isLowSurrogate(raw.charAt(index + 1))

  private def replaceUnpairedSurrogates(raw: String, firstUnpaired: Int): String =
    val len = raw.length
    val sanitized = new java.lang.StringBuilder(len)
    val _ = sanitized.append(raw, 0, firstUnpaired)
    var index = firstUnpaired
    while index < len do
      val ch = raw.charAt(index)
      if isPairedHighSurrogate(raw, index, ch) then
        val _ = sanitized.append(ch).append(raw.charAt(index + 1))
        index += 2
      else if Character.isSurrogate(ch) then
        val _ = sanitized.append(ReplacementChar)
        index += 1
      else
        val _ = sanitized.append(ch)
        index += 1
    sanitized.toString
