package com.worxbend.chillmate.platform.panel

import scala.scalajs.js

/** One sample of one gauge over time. */
private[panel] final case class Point(atMillis: Double, value: Double)

/** Lowest, highest, and mean of a series. */
private[panel] final case class SeriesStats(low: Double, high: Double, mean: Double)

private[panel] object Series:
  /** Samples with an unreadable time are dropped. The result is in time order. */
  def of(rows: Vector[SampleRow]): Vector[Point] =
    rows
      .flatMap { row =>
        val at = js.Date.parse(row.observed_at)
        Option.when(!at.isNaN && row.value.isFinite)(Point(at, row.value))
      }
      .sortBy(_.atMillis)

  /** Averages the points into at most buckets equal slices of time, so a chart draws a few hundred
    * points however many scrapes there were. An empty slice is skipped, which leaves a gap.
    */
  def downsample(points: Vector[Point], buckets: Int): Vector[Point] =
    if points.length <= buckets || buckets <= 0 then points
    else
      val start = points.head.atMillis
      val span = math.max(1d, points.last.atMillis - start)
      points
        .groupBy(point => math.min(buckets - 1, ((point.atMillis - start) / span * buckets).toInt))
        .toVector
        .sortBy(_._1)
        .map((_, slice) => Point(slice.map(_.atMillis).sum / slice.length, slice.map(_.value).sum / slice.length))

  def stats(points: Vector[Point]): Option[SeriesStats] =
    Option.when(points.nonEmpty) {
      val values = points.map(_.value)
      SeriesStats(values.min, values.max, values.sum / values.length)
    }
