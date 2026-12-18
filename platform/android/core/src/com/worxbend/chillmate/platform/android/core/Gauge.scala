package com.worxbend.chillmate.platform.android.core

/** The gauges the hub exports, with the words the app shows for them. Same table as the web panel. */
enum Gauge(val metric: String, val key: String, val label: String, val unit: String, val scale: GaugeScale):
  case Temperature
      extends Gauge("mijia_temperature_celsius", "temperature", "Temperature", "°C", GaugeScale(10, 35, 1, 2))
  case Humidity extends Gauge("mijia_humidity_percent", "humidity", "Humidity", "%", GaugeScale(0, 100, 0, 10))
  case Battery extends Gauge("mijia_battery_percent", "battery", "Battery", "%", GaugeScale(0, 100, 0, 10))
  case Weight extends Gauge("mijia_weight_kilograms", "weight", "Weight", "kg", GaugeScale(0, 150, 1, 2))
  case Signal extends Gauge("mijia_rssi_dbm", "signal", "Signal", "dBm", GaugeScale(-100, -30, 0, 10))
  case Age extends Gauge("mijia_reading_age_seconds", "age", "Age", "seconds", GaugeScale(0, 600, 0, 60))

object Gauge:
  private val ByMetric: Map[String, Gauge] = values.iterator.map(gauge => gauge.metric -> gauge).toMap
  private val ByKey: Map[String, Gauge] = values.iterator.map(gauge => gauge.key -> gauge).toMap

  def of(metric: String): Option[Gauge] = ByMetric.get(metric)

  def fromKey(key: String): Option[Gauge] = ByKey.get(key)

  /** The gauges a person can chart on the sensor screen. */
  val Charted: Vector[Gauge] = Vector(Temperature, Humidity, Battery)

  /** A battery at or under this level is drawn in red. */
  val LowBatteryPercent: Double = 20d

  /** The rings on the sensor screen. */
  val Rings: Vector[Gauge] = Vector(Temperature, Humidity, Battery, Signal)

/** Ring bounds, the decimals shown, and the smallest value range a chart spans, so a small
  * wobble does not fill the whole height.
  */
final case class GaugeScale(low: Double, high: Double, decimals: Int, minSpan: Double):
  /** Where value sits between low and high, from 0 to 1. */
  def fraction(value: Double): Double =
    if !value.isFinite || high <= low then 0d
    else math.min(1d, math.max(0d, (value - low) / (high - low)))
