package com.worxbend.chillmate.platform.dash

import java.util.Locale

object GaugeValue:
  /** At most four decimals, trailing zeros dropped, and no negative zero. */
  def show(value: Double): String =
    val text = String.format(Locale.ROOT, "%.4f", value)
    val trimmed = trimFraction(text)
    if trimmed == "-0" then "0" else trimmed

  private def trimFraction(text: String): String =
    if !text.contains('.') then text
    else
      val lastNonZero = text.lastIndexWhere(_ != '0')
      val end =
        if lastNonZero < 0 then 0
        else if text.charAt(lastNonZero) == '.' then lastNonZero
        else lastNonZero + 1
      text.substring(0, end)
