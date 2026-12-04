package com.worxbend.chillmate.platform.dash

object GaugeValue:
  /** At most four decimals, trailing zeros dropped, and no negative zero. */
  def show(value: Double): String =
    val text = String.format(java.util.Locale.ROOT, "%.4f", value)
    val trimmed = text.replaceAll("0+$", "").replaceAll("\\.$", "")
    if trimmed == "-0" then "0" else trimmed
