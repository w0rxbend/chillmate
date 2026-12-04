package com.worxbend.chillmate.platform.panel

import scala.scalajs.js

/** The selection in the location hash. The hash comes from the address bar, so it is untrusted. */
private[panel] object PanelHash:
  def read(raw: String): Selection =
    val body = if raw.startsWith("#") then raw.substring(1) else raw
    val pairs = body.split('&').flatMap(pair).toMap
    Selection(
      pairs.get("hub").filter(_.nonEmpty),
      pairs.get("sensor").filter(_.nonEmpty),
      pairs.get("metric").filter(_.nonEmpty),
      Window.parse(pairs.get("window"))
    )

  def write(selection: Selection): String =
    val pairs = Vector(
      selection.hub.map(value => "hub" -> value),
      selection.sensor.map(value => "sensor" -> value),
      selection.metric.map(value => "metric" -> value),
      Some("window" -> selection.window.wire)
    ).flatten
    "#" + pairs.map((key, value) => s"${encode(key)}=${encode(value)}").mkString("&")

  /** A pair that does not decode is dropped. The page token is never restored from a link. */
  private def pair(raw: String): Option[(String, String)] =
    val at = raw.indexOf('=')
    if at <= 0 then None
    else
      for
        key <- decode(raw.substring(0, at)) if key != "page_token"
        value <- decode(raw.substring(at + 1))
      yield key -> value

  private def encode(value: String): String = js.URIUtils.encodeURIComponent(value)

  private def decode(value: String): Option[String] =
    try Some(js.URIUtils.decodeURIComponent(value))
    catch case malformed: js.JavaScriptException if malformed.exception.isInstanceOf[js.URIError] => None
