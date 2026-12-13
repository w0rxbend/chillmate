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
      (points.headOption, points.lastOption) match
        case (Some(first), Some(last)) => bucketAverage(points, buckets, first.atMillis, math.max(1d, last.atMillis - first.atMillis))
        case _                         => points

  private def bucketAverage(points: Vector[Point], buckets: Int, start: Double, span: Double): Vector[Point] =
    val timeSums = new Array[Double](buckets)
    val valueSums = new Array[Double](buckets)
    val counts = new Array[Int](buckets)
    points.foreach { point =>
      val index = bucketIndex(point.atMillis, start, span, buckets)
      timeSums(index) += point.atMillis
      valueSums(index) += point.value
      counts(index) += 1
    }
    val averaged = Vector.newBuilder[Point]
    var idx = 0
    while idx < buckets do
      val count = counts(idx)
      if count > 0 then averaged += Point(timeSums(idx) / count, valueSums(idx) / count)
      idx += 1
    averaged.result()

  private def bucketIndex(atMillis: Double, start: Double, span: Double, buckets: Int): Int =
    val scaled = (atMillis - start) / span * buckets
    if !scaled.isFinite || scaled <= 0d then 0
    else if scaled >= buckets then buckets - 1
    else scaled.toInt

  def stats(points: Vector[Point]): Option[SeriesStats] =
    points.headOption.map { first =>
      var low = first.value
      var high = first.value
      var sum = 0d
      points.foreach { point =>
        val value = point.value
        if value < low then low = value
        if value > high then high = value
        sum += value
      }
      SeriesStats(low, high, sum / points.length)
    }
