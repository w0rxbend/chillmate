package com.worxbend.chillmate.platform.panel

/** The gauges the hub exports, with the words the page shows for them. */
private[panel] enum Gauge(val metric: String, val label: String, val unit: String):
  case Temperature extends Gauge("mijia_temperature_celsius", "Temperature", "°C")
  case Humidity extends Gauge("mijia_humidity_percent", "Humidity", "%")
  case Battery extends Gauge("mijia_battery_percent", "Battery", "%")
  case Weight extends Gauge("mijia_weight_kilograms", "Weight", "kg")
  case Signal extends Gauge("mijia_rssi_dbm", "Signal", "dBm")
  case Age extends Gauge("mijia_reading_age_seconds", "Age", "seconds")

private[panel] object Gauge:
  def of(metric: String): Option[Gauge] = values.find(_.metric == metric)
