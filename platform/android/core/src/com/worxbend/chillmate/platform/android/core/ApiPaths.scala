package com.worxbend.chillmate.platform.android.core

import java.nio.charset.StandardCharsets

/** The GET URLs the app reads. Every list asks for the largest page the API serves. */
object ApiPaths:
  val PageSize: Int = 1000
  private val Unreserved: String = "-_.~"
  private val Hex: String = "0123456789ABCDEF"

  def hubs(base: BaseUrl, token: Option[String]): String =
    s"${base.value}/v1/hubs${query(paging(token))}"

  def sensors(base: BaseUrl, hubName: String, token: Option[String]): String =
    s"${base.value}/v1/hubs/${segment(hubName)}/sensors${query(paging(token))}"

  /** interval_end is left out when the slice has no end. Every page of one slice sends the same bounds.
    * The hub comes from the sensor's own name, so no rooms list is needed.
    */
  def samples(base: BaseUrl, sensor: RoomId, gauge: Gauge, slice: Slice, token: Option[String]): String =
    val pairs = Vector("metric" -> gauge.metric, "interval_start" -> Instants.stamp(slice.startMillis)) ++
      slice.endMillis.toVector.map(end => "interval_end" -> Instants.stamp(end)) ++
      paging(token)
    s"${base.value}/v1/hubs/${segment(sensor.hub)}/sensors/${segment(sensor.value)}/samples${query(pairs)}"

  private def paging(token: Option[String]): Vector[(String, String)] =
    Vector("page_size" -> PageSize.toString) ++ token.toVector.map("page_token" -> _)

  /** The id after the last slash of a resource name, encoded so it stays one path segment. */
  private def segment(name: String): String =
    val raw = Option(name).getOrElse("")
    val id = raw.substring(raw.lastIndexOf('/') + 1)
    id match
      case "."  => "%2E"
      case ".." => "%2E%2E"
      case _    => encode(id)

  private def query(pairs: Vector[(String, String)]): String =
    pairs.map((key, value) => s"${encode(key)}=${encode(value)}").mkString("?", "&", "")

  /** RFC 3986 percent-encoding of UTF-8. An unpaired surrogate becomes U+FFFD. */
  def encode(raw: String): String =
    val out = java.lang.StringBuilder()
    Option(raw).getOrElse("").codePoints().forEach { codePoint =>
      val safe = if codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE then 0xfffd else codePoint
      if isUnreserved(safe) then
        val _ = out.appendCodePoint(safe)
      else
        String(Character.toChars(safe)).getBytes(StandardCharsets.UTF_8).foreach { byte =>
          val _ = out.append('%').append(Hex.charAt((byte >> 4) & 0xf)).append(Hex.charAt(byte & 0xf))
        }
    }
    out.toString

  private def isUnreserved(codePoint: Int): Boolean =
    (codePoint >= 'a' && codePoint <= 'z') ||
      (codePoint >= 'A' && codePoint <= 'Z') ||
      (codePoint >= '0' && codePoint <= '9') ||
      (codePoint < 128 && Unreserved.indexOf(codePoint) >= 0)
