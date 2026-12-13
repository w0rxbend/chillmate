package com.worxbend.chillmate.platform.panel

import wvlet.uni.json.JSON.JSONObject
import wvlet.uni.weaver.Weaver

private[panel] final case class SensorRow(
    name: String,
    display_name: String,
    mac: String,
    latest_samples: Seq[SampleRow]
) derives Weaver:
  def isValidWire: Boolean =
    WirePage.nonEmptyString(name) &&
      WirePage.nonNullStrings(display_name, mac) &&
      WirePage.validRows(latest_samples)(_.isValidWire)

private[panel] object SensorRow:
  def isValidJson(raw: JSONObject): Boolean =
    WirePage.hasNonEmptyString(raw, "name") &&
      WirePage.hasStrings(raw, "display_name", "mac") &&
      WirePage.hasValidObjectArray(raw, "latest_samples")(SampleRow.isValidJson)

private[panel] final case class SensorPage(sensors: Seq[SensorRow], next_page_token: Option[String])
    extends WirePage[SensorRow] derives Weaver:
  def rowsOnPage: Vector[SensorRow] = sensors.toVector

  def rowsField: String = "sensors"

  def isValidWire: Boolean =
    WirePage.validRows(sensors)(_.isValidWire)

  def isValidRowJson(rawRow: JSONObject): Boolean =
    SensorRow.isValidJson(rawRow)
