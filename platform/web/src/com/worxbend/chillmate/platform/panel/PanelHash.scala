package com.worxbend.chillmate.platform.panel

import scala.scalajs.js

/** The selection in the location hash. The hash comes from the address bar, so it is untrusted:
  * an unknown gauge or window falls back to temperature over 24 hours.
  */
private[panel] object PanelHash:
  def read(raw: String): DashSelection =
    val body = if raw.startsWith("#") then raw.substring(1) else raw
    val pairs = body.split('&').flatMap(pair).toMap
    DashSelection(
      pairs.get("room").filter(_.nonEmpty).map(RoomId(_)),
      pairs.get("gauge").flatMap(key => Gauge.Charted.find(_.key == key)).getOrElse(Gauge.Temperature),
      Window.parse(pairs.get("window")),
    )

  def write(selection: DashSelection): String =
    val pairs = Vector(
      selection.room.map(room => "room" -> room.value),
      Some("gauge" -> selection.gauge.key),
      Some("window" -> selection.window.wire),
    ).flatten
    "#" + pairs.map((key, value) => s"${encode(key)}=${encode(value)}").mkString("&")

  /** A pair that does not decode is dropped. */
  private def pair(raw: String): Option[(String, String)] =
    val at = raw.indexOf('=')
    if at <= 0 then None
    else
      for
        key <- decode(raw.substring(0, at))
        value <- decode(raw.substring(at + 1))
      yield key -> value

  private def encode(value: String): String = js.URIUtils.encodeURIComponent(value)

  private def decode(value: String): Option[String] =
    try Some(js.URIUtils.decodeURIComponent(value))
    catch case malformed: js.JavaScriptException if malformed.exception.isInstanceOf[js.URIError] => None
