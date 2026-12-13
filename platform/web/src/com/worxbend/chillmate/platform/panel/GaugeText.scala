package com.worxbend.chillmate.platform.panel

private[panel] object GaugeText:
  private val SecondsPerMinute: Double = 60d
  private val SecondsPerHour: Double = 3600d
  private val SecondsPerDay: Double = 86400d

  def number(value: Double): String =
    // Long.MaxValue.toDouble rounds up to 2^63, so strict < avoids saturating 2^63 to Long.MaxValue.
    if value.isFinite && value == math.rint(value) && value >= Long.MinValue.toDouble && value < Long.MaxValue.toDouble
    then value.toLong.toString
    else value.toString

  /** The value with the decimals its gauge shows. Negative zero shows as zero. */
  def value(gauge: Gauge, reading: Double): String =
    if !reading.isFinite then "–"
    else
      val text = s"%.${gauge.scale.decimals}f".format(reading)
      if isNegativeZeroText(text) then text.substring(1) else text

  /** Whole minutes, hours, or days since a moment, for a person reading a dashboard. */
  def elapsed(seconds: Double): String =
    if !seconds.isFinite then ""
    else if seconds < SecondsPerMinute then "just now"
    else if seconds < SecondsPerHour then s"${(seconds / SecondsPerMinute).toInt} min ago"
    else if seconds < SecondsPerDay then s"${(seconds / SecondsPerHour).toInt} h ago"
    else s"${math.floor(seconds / SecondsPerDay).toLong} d ago"

  private def isNegativeZeroText(text: String): Boolean =
    if !text.startsWith("-0") then false
    else if text.length == 2 then true
    else text.length > 3 && text.charAt(2) == '.' && allZerosFrom(text, 3)

  private def allZerosFrom(text: String, start: Int): Boolean =
    (start until text.length).forall(text.charAt(_) == '0')
