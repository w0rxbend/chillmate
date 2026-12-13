package com.worxbend.chillmate.platform.panel

import scala.scalajs.js

/** One sample of one gauge over time. */
private[panel] final case class Point(atMillis: Double, value: Double)

/** Lowest, highest, and mean of a series. */
private[panel] final case class SeriesStats(low: Double, high: Double, mean: Double)

private[panel] object Series:
  /** Samples with an unreadable time or a non-finite value are dropped. The result is in time order. */
  def of(rows: Vector[SampleRow]): Vector[Point] =
    rows
      .flatMap { row =>
        val at = js.Date.parse(row.observed_at)
        Option.when(!at.isNaN && row.value.isFinite)(Point(at, row.value))
      }
      .sortBy(_.atMillis)

  /** Averages finite points into at most buckets equal slices of time, so a chart draws a few hundred
    * points however many scrapes there were. Non-finite points are dropped; an empty slice is skipped,
    * which leaves a gap.
    */
  def downsample(points: Vector[Point], buckets: Int): Vector[Point] =
    val finite = finitePoints(points)
    if finite.isEmpty || finite.length <= buckets || buckets <= 0 then finite
    else
      val start = finite(0).atMillis
      val end = finite(finite.length - 1).atMillis
      val rawSpan = end - start
      val span = if !rawSpan.isFinite then 1d else math.max(1d, rawSpan)
      bucketAverage(finite, buckets, start, span)

  private def isFinitePoint(point: Point): Boolean =
    point.atMillis.isFinite && point.value.isFinite

  private def finitePoints(points: Vector[Point]): Vector[Point] =
    if points.forall(isFinitePoint) then points
    else points.filter(isFinitePoint)

  /** Accumulates offsets from start in primitive arrays so summing >5,004 epoch-ms timestamps does not lose ULP precision. */
  private def bucketAverage(points: Vector[Point], buckets: Int, start: Double, span: Double): Vector[Point] =
    val timeOffsets = new Array[Double](buckets)
    val valueSums = new Array[Double](buckets)
    val counts = new Array[Int](buckets)
    var index = 0
    while index < points.length do
      val point = points(index)
      val bucket = bucketIndex(point.atMillis, start, span, buckets)
      timeOffsets(bucket) += point.atMillis - start
      valueSums(bucket) += point.value
      counts(bucket) += 1
      index += 1
    val averaged = Vector.newBuilder[Point]
    var bucket = 0
    while bucket < buckets do
      val count = counts(bucket)
      if count > 0 then
        averaged += Point(start + timeOffsets(bucket) / count, valueSums(bucket) / count)
      bucket += 1
    averaged.result()

  private def bucketIndex(atMillis: Double, start: Double, span: Double, buckets: Int): Int =
    val scaled = (atMillis - start) / span * buckets
    if !scaled.isFinite || scaled <= 0d then 0
    else if scaled >= buckets then buckets - 1
    else scaled.toInt

  /** Computes lowest, highest, and mean over finite values, ignoring non-finite readings. */
  def stats(points: Vector[Point]): Option[SeriesStats] =
    var low = Double.PositiveInfinity
    var high = Double.NegativeInfinity
    var sum = 0d
    var count = 0
    var index = 0
    while index < points.length do
      val reading = points(index).value
      if reading.isFinite then
        if reading < low then low = reading
        if reading > high then high = reading
        sum += reading
        count += 1
      index += 1
    Option.when(count > 0)(SeriesStats(low, high, sum / count))
