package com.worxbend.chillmate.platform.android.core

/** The figures across every room for the header. Silent rooms are left out of the means. */
final case class HomeSummary(meanTemperature: Option[Double], meanHumidity: Option[Double], live: Int, total: Int)

object HomeSummary:
  def of(rooms: Vector[Room], nowMillis: Long): HomeSummary =
    val heard = rooms.filterNot(_.freshness(nowMillis) == Freshness.Silent)
    HomeSummary(
      mean(heard.flatMap(_.value(Gauge.Temperature))),
      mean(heard.flatMap(_.value(Gauge.Humidity))),
      rooms.count(_.freshness(nowMillis) == Freshness.Live),
      rooms.length,
    )

  /** One line, such as "5 of 6 live · 19.4 °C · 45%". A wrap falls after a dot, never before one. */
  def line(summary: HomeSummary): String =
    val counts =
      if summary.total == 0 then "No sensors"
      else if summary.total == 1 then s"${summary.live} of 1 sensor live"
      else s"${summary.live} of ${summary.total} sensors live"
    val temperature = summary.meanTemperature.map(GaugeText.withUnit(Gauge.Temperature, _))
    val humidity = summary.meanHumidity.map(GaugeText.withUnit(Gauge.Humidity, _))
    (Vector(counts) ++ temperature ++ humidity).mkString(Separator)

  /** The dot between parts: glued to the part before it, with a breakable space after. */
  val Separator: String = s"${GaugeText.Glue}· "

  private def mean(values: Vector[Double]): Option[Double] =
    Option.when(values.nonEmpty)(values.sum / values.length)
