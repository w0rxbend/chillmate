package chillmate.platform.board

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

  def show(value: Double): String =
    val text = String.format(java.util.Locale.ROOT, "%.4f", value)
    val trimmed = text.replaceAll("0+$", "").replaceAll("\\.$", "")
    if trimmed == "-0" then "0" else trimmed

  private def safe(metric: String): Boolean =
    metric.nonEmpty && metric.forall(ch => ch.isLetterOrDigit || ch == '_')
