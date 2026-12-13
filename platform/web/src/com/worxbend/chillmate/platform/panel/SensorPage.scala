package com.worxbend.chillmate.platform.panel

import wvlet.uni.weaver.Weaver

private[panel] final case class SensorRow(
    name: String,
    display_name: String,
    mac: String,
    latest_samples: Seq[SampleRow]
) derives Weaver:
  def isValidWire: Boolean =
    WirePage.nonNullStrings(name, display_name, mac) && WirePage.validRows(latest_samples)(_.isValidWire)

private[panel] final case class SensorPage(sensors: Seq[SensorRow], next_page_token: Option[String])
    extends WirePage[SensorRow] derives Weaver:
  def rowsOnPage: Vector[SensorRow] = sensors.toVector

  override def rowsField: Option[String] = Some("sensors")

  override def isValidWire: Boolean =
    WirePage.validRows(sensors)(_.isValidWire)
