package com.worxbend.chillmate.platform.dash

object GaugeLabel:
  def of(metric: String): String =
    metric match
      case "mijia_temperature_celsius" => "temperature C"
      case "mijia_humidity_percent"    => "humidity %"
      case "mijia_battery_percent"     => "battery %"
      case "mijia_weight_kilograms"    => "weight kg"
      case "mijia_rssi_dbm"            => "rssi dBm"
      case "mijia_reading_age_seconds" => "age s"
      case other if safe(other)        => other
      case _                           => "metric"

  private def safe(metric: String): Boolean =
    metric != null && metric.nonEmpty && metric.forall(isAsciiMetricChar)

  private def isAsciiMetricChar(ch: Char): Boolean =
    isAsciiLetter(ch) || isAsciiDigit(ch) || ch == '_'

  private def isAsciiLetter(ch: Char): Boolean =
    (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z')

  private def isAsciiDigit(ch: Char): Boolean =
    ch >= '0' && ch <= '9'
