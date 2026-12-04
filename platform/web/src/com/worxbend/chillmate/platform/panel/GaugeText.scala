package com.worxbend.chillmate.platform.panel

private[panel] object GaugeText:
  /** An unknown metric shows its own name. */
  def label(metric: String): String = Gauge.of(metric).fold(metric)(_.label)

  /** An unknown metric has no unit. */
  def unit(metric: String): String = Gauge.of(metric).fold("")(_.unit)

  def number(value: Double): String =
    if value.isFinite && value == math.rint(value) && math.abs(value) <= Long.MaxValue.toDouble then
      value.toLong.toString
    else value.toString
