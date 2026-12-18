package com.worxbend.chillmate.platform.android.core

/** The words on a room card, and the one sentence a screen reader says for it. */
object CardText:
  private val DaySeconds: Double = Window.Day.spanMillis / 1000d

  /** "24 h low 18.1°, high 19.4°". With no trend: a note that it is coming, or, for a sensor
    * last heard over a day ago, that there is nothing to collect.
    */
  def range(trend: Vector[Point], silentSeconds: Option[Double]): String =
    Series.stats(trend) match
      case Some(stats) => s"24 h low ${degrees(stats.low)}, high ${degrees(stats.high)}"
      case None if silentSeconds.exists(_ >= DaySeconds) => "No readings in the last 24 h"
      case None => "Collecting the last 24 h"

  def spoken(room: Room, nowMillis: Long): String =
    def said(gauge: Gauge, missing: String)(words: String => String): String =
      room.value(gauge).fold(missing)(value => words(GaugeText.value(gauge, value)))
    val temperature = said(Gauge.Temperature, "no temperature")(value => s"$value °C")
    val humidity = said(Gauge.Humidity, "no humidity")(value => s"humidity $value%")
    val battery = said(Gauge.Battery, "no battery level")(value => s"battery $value%")
    val heard = Freshness.text(room.silentSeconds(nowMillis))
    s"${DisplayText.roomName(room.title)}, $temperature, $humidity, $battery, $heard. Open details."

  /** The line under the sensor screen title, such as "Live · sensor A4:C1:38:6C:56:62". */
  def heard(room: Room, nowMillis: Long): String =
    s"${Freshness.text(room.silentSeconds(nowMillis))}${HomeSummary.Separator}sensor ${room.mac}"

  private def degrees(value: Double): String = s"${GaugeText.value(Gauge.Temperature, value)}°"
