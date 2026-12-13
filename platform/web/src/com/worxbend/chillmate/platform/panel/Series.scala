package com.worxbend.chillmate.platform.panel

import scala.scalajs.js

/** One sample of one gauge over time. */
private[panel] final case class Point(atMillis: Double, value: Double)

/** Lowest, highest, and mean of a series. */
private[panel] final case class SeriesStats(low: Double, high: Double, mean: Double)

private[panel] object Series:
  private final case class BucketAcc(timeSum: Double, valueSum: Double, count: Int):
    def combine(other: BucketAcc): BucketAcc =
      BucketAcc(timeSum + other.timeSum, valueSum + other.valueSum, count + other.count)

    def toPoint: Point = Point(timeSum / count, valueSum / count)

  private final case class StatsAcc(low: Double, high: Double, sum: Double, count: Int):
    def add(value: Double): StatsAcc =
      StatsAcc(
        if value < low then value else low,
        if value > high then value else high,
        sum + value,
        count + 1,
      )

    def toStats: SeriesStats = SeriesStats(low, high, sum / count)

  /** Samples with an unreadable time or a non-finite value are dropped. The result is in time order. */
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
        case (Some(first), Some(last)) =>
          bucketAverage(points, buckets, first.atMillis, math.max(1d, last.atMillis - first.atMillis))
        case _ => points

  private def bucketAverage(points: Vector[Point], buckets: Int, start: Double, span: Double): Vector[Point] =
    val grouped = points.groupMapReduce(point => bucketIndex(point.atMillis, start, span, buckets))(point =>
      BucketAcc(point.atMillis, point.value, 1)
    )(_.combine(_))
    (0 until buckets).iterator.flatMap(index => grouped.get(index).map(_.toPoint)).toVector

  private def bucketIndex(atMillis: Double, start: Double, span: Double, buckets: Int): Int =
    val scaled = (atMillis - start) / span * buckets
    if !scaled.isFinite || scaled <= 0d then 0
    else if scaled >= buckets then buckets - 1
    else scaled.toInt

  def stats(points: Vector[Point]): Option[SeriesStats] =
    points.headOption.map { first =>
      points.iterator
        .drop(1)
        .foldLeft(StatsAcc(first.value, first.value, first.value, 1))((acc, point) => acc.add(point.value))
        .toStats
    }
