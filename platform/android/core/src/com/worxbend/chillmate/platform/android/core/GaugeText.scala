package com.worxbend.chillmate.platform.android.core

import java.util.Locale

/** Numbers and ages as the app writes them. A dot for decimals on every phone, like the web panel. */
object GaugeText:
  private val SecondsPerMinute: Double = 60d
  private val SecondsPerHour: Double = 3600d
  private val SecondsPerDay: Double = 86400d
  private val Missing: String = "–"

  /** A no-break space: a number and its unit, or a separator and the word before it, stay on one line. */
  val Glue: String = "\u00A0"

  /** The value with the decimals its gauge shows. Negative zero shows as zero. */
  def value(gauge: Gauge, reading: Double): String =
    if !reading.isFinite then Missing
    else
      val text = s"%.${gauge.scale.decimals}f".formatLocal(Locale.ROOT, reading)
      if isNegativeZero(text) then text.substring(1) else text

  /** The value, or a dash when there is none. */
  def maybe(gauge: Gauge, reading: Option[Double]): String =
    reading.fold(Missing)(value(gauge, _))

  /** The value and its unit, such as 18.8 °C or 46%. The space before a unit does not break. */
  def withUnit(gauge: Gauge, reading: Double): String =
    val shown = value(gauge, reading)
    if gauge.unit == "%" then s"$shown%" else s"$shown$Glue${gauge.unit}"

  /** Whole minutes, hours, or days since a moment, for a person reading a dashboard. */
  def elapsed(seconds: Double): String =
    if !seconds.isFinite then ""
    else if seconds < SecondsPerMinute then "just now"
    else if seconds < SecondsPerHour then s"${(seconds / SecondsPerMinute).toInt} min ago"
    else if seconds < SecondsPerDay then s"${(seconds / SecondsPerHour).toInt} h ago"
    else s"${math.floor(seconds / SecondsPerDay).toLong} d ago"

  private def isNegativeZero(text: String): Boolean =
    text.startsWith("-") && text.drop(1).forall(ch => ch == '0' || ch == '.')
