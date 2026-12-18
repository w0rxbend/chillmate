package com.worxbend.chillmate.platform.android.core

/** One sample of one gauge over time. */
final case class Point(atMillis: Long, value: Double)

/** Lowest, highest, and mean of a series. */
final case class SeriesStats(low: Double, high: Double, mean: Double)

object Series:
  /** Samples with an unreadable time or a non-finite value are dropped. The result is in time order. */
  def of(rows: Vector[SampleRow]): Vector[Point] =
    rows
      .flatMap { row =>
        Instants.millis(row.observedAt).filter(_ => row.value.isFinite).map(Point(_, row.value))
      }
      .sortBy(_.atMillis)

  /** Averages points into at most buckets equal slices of time, so a chart draws a few hundred
    * points however many scrapes there were. An empty slice is skipped, which leaves a gap.
    * points must be in time order.
    */
  def downsample(points: Vector[Point], buckets: Int): Vector[Point] =
    val finite = points.filter(_.value.isFinite)
    if finite.length <= buckets || buckets <= 0 then finite
    else
      val start = finite.head.atMillis
      val span = math.max(1L, finite.last.atMillis - start)
      val offsets = new Array[Long](buckets)
      val sums = new Array[Double](buckets)
      val counts = new Array[Int](buckets)
      finite.foreach { point =>
        val bucket = bucketOf(point.atMillis - start, span, buckets)
        offsets(bucket) += point.atMillis - start
        sums(bucket) += point.value
        counts(bucket) += 1
      }
      (0 until buckets).iterator
        .filter(counts(_) > 0)
        .map(bucket => Point(start + offsets(bucket) / counts(bucket), sums(bucket) / counts(bucket)))
        .toVector

  private def bucketOf(offset: Long, span: Long, buckets: Int): Int =
    val scaled = (offset.toDouble / span.toDouble * buckets).toInt
    math.min(buckets - 1, math.max(0, scaled))

  /** Lowest, highest, and mean over finite values. None when there are none. */
  def stats(points: Vector[Point]): Option[SeriesStats] =
    val values = points.iterator.map(_.value).filter(_.isFinite).toVector
    Option.when(values.nonEmpty)(SeriesStats(values.min, values.max, values.sum / values.length))
