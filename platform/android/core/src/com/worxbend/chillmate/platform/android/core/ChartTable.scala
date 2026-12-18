package com.worxbend.chillmate.platform.android.core

import java.time.ZoneId

/** One row of the chart as a table: when, and the value with its unit. */
final case class TableRow(time: String, value: String):
  /** What a screen reader says for the row. */
  def spoken: String = s"$time, $value"

/** The chart's numbers as rows, newest first, for screen readers and for anyone who wants them.
  * Same rows as the web panel's "Show as a table".
  */
object ChartTable:
  val MaxRows: Int = 48

  def rows(points: Vector[Point], gauge: Gauge, window: Window, zone: ZoneId): Vector[TableRow] =
    Series.downsample(points, MaxRows).reverse.map { point =>
      TableRow(DisplayText.moment(point.atMillis, window, zone), GaugeText.withUnit(gauge, point.value))
    }

  /** Says what the rows are, and whether samples were averaged into them. */
  def caption(gauge: Gauge, samples: Int, rows: Int): String =
    if samples > rows then s"${gauge.label}, newest first: $samples samples averaged into $rows rows"
    else s"${gauge.label}, newest first: ${count(rows)}"

  private def count(n: Int): String = if n == 1 then "1 sample" else s"$n samples"
