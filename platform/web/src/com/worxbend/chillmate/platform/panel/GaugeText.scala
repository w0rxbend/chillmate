package com.worxbend.chillmate.platform.panel

private[panel] object GaugeText:
  def number(value: Double): String =
    if value.isFinite && value == math.rint(value) && math.abs(value) <= Long.MaxValue.toDouble then
      value.toLong.toString
    else value.toString

  /** The value with the decimals its gauge shows. Negative zero shows as zero. */
  def value(gauge: Gauge, reading: Double): String =
    val text = s"%.${gauge.scale.decimals}f".format(reading)
    if text.matches("-0(\\.0+)?") then text.substring(1) else text

  /** Whole minutes, hours, or days since a moment, for a person reading a dashboard. */
  def elapsed(seconds: Double): String =
    val SecondsPerMinute = 60d
    val SecondsPerHour = 3600d
    val SecondsPerDay = 86400d
    if seconds < SecondsPerMinute then "just now"
    else if seconds < SecondsPerHour then s"${(seconds / SecondsPerMinute).toInt} min ago"
    else if seconds < SecondsPerDay then s"${(seconds / SecondsPerHour).toInt} h ago"
    else s"${(seconds / SecondsPerDay).toInt} d ago"
