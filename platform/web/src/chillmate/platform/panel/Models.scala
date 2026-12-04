package chillmate.platform.panel

import wvlet.uni.weaver.Weaver

final case class HubRow(
    name: String,
    metrics_url: String,
    create_time: String,
    update_time: String
) derives Weaver

final case class HubPage(hubs: Seq[HubRow], next_page_token: Option[String]) derives Weaver

final case class SampleRow(
    name: String,
    metric: String,
    value: Double,
    observed_at: String,
    scrape: String
) derives Weaver

final case class SamplePage(samples: Seq[SampleRow], next_page_token: Option[String]) derives Weaver

final case class SensorRow(
    name: String,
    display_name: String,
    mac: String,
    latest_samples: Seq[SampleRow]
) derives Weaver

final case class SensorPage(sensors: Seq[SensorRow], next_page_token: Option[String]) derives Weaver

object GaugeText:
  def label(metric: String): String =
    metric match
      case "mijia_temperature_celsius" => "Temperature"
      case "mijia_humidity_percent"    => "Humidity"
      case "mijia_battery_percent"     => "Battery"
      case "mijia_weight_kilograms"    => "Weight"
      case "mijia_rssi_dbm"            => "Signal"
      case "mijia_reading_age_seconds" => "Age"
      case other                       => other

  def unit(metric: String): String =
    metric match
      case "mijia_temperature_celsius" => "°C"
      case "mijia_humidity_percent"    => "%"
      case "mijia_battery_percent"     => "%"
      case "mijia_weight_kilograms"    => "kg"
      case "mijia_rssi_dbm"            => "dBm"
      case "mijia_reading_age_seconds" => "seconds"
      case _                           => ""

  def number(value: Double): String =
    if value.isFinite && value == math.rint(value) && math.abs(value) <= Long.MaxValue.toDouble then
      value.toLong.toString
    else value.toString

object PanelPaths:
  def hubs(token: Option[String]): String = "/v1/hubs" + page(token)

  def sensors(hubName: String, token: Option[String]): String =
    s"/v1/hubs/${segment(hubName)}/sensors" + page(token)

  def sensor(hubName: String, sensorName: String): String =
    s"/v1/hubs/${segment(hubName)}/sensors/${segment(sensorName)}"

  def samples(
      hubName: String,
      sensorName: String,
      metric: String,
      start: String,
      end: String,
      token: Option[String]
  ): String =
    val pairs = Vector(
      "metric" -> metric,
      "interval_start" -> start,
      "interval_end" -> end
    ) ++ token.toVector.map(value => "page_token" -> value)
    s"/v1/hubs/${segment(hubName)}/sensors/${segment(sensorName)}/samples${query(pairs)}"

  private def segment(name: String): String =
    val slash = name.lastIndexOf('/')
    val id = if slash < 0 then name else name.substring(slash + 1)
    scala.scalajs.js.URIUtils.encodeURIComponent(id)

  private def page(token: Option[String]): String =
    token match
      case None        => ""
      case Some(value) => query(Vector("page_token" -> value))

  private def query(pairs: Vector[(String, String)]): String =
    pairs
      .map { case (key, value) =>
        s"${scala.scalajs.js.URIUtils.encodeURIComponent(key)}=${scala.scalajs.js.URIUtils.encodeURIComponent(value)}"
      }
      .mkString("?", "&", "")
