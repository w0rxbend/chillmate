package com.worxbend.chillmate.platform.android.core

/** The time and value range a chart maps onto its box. Higher values sit nearer the top. */
final case class PlotDomain(startMillis: Long, endMillis: Long, low: Double, high: Double):
  def x(atMillis: Long, width: Double): Double =
    val span = endMillis - startMillis
    if !width.isFinite || width <= 0d || span <= 0L then 0d
    else Plot.clamp((atMillis - startMillis).toDouble / span.toDouble * width, 0d, width)

  def y(value: Double, height: Double): Double =
    val span = high - low
    if !height.isFinite || height <= 0d then 0d
    else if !span.isFinite || span <= 0d || !value.isFinite then height / 2
    else Plot.clamp(height - (value - low) / span * height, 0d, height)

object Plot:
  private val MinGapMillis: Long = 600000L
  private val SpanSlices: Long = 40L

  /** The value range of the points, padded so a flat line sits mid-box. minSpan keeps small
    * wobbles from filling the whole height.
    */
  def domain(points: Vector[Point], startMillis: Long, endMillis: Long, minSpan: Double): PlotDomain =
    Series.stats(points) match
      case None => PlotDomain(startMillis, endMillis, 0d, 1d)
      case Some(stats) =>
        val pad = math.max(0d, minSpan - (stats.high - stats.low)) / 2
        PlotDomain(startMillis, endMillis, stats.low - pad, stats.high + pad)

  /** The window ending now, or at the newest sample when the server clock is ahead of the phone. */
  def windowDomain(points: Vector[Point], nowMillis: Long, spanMillis: Long, minSpan: Double): PlotDomain =
    val end = points.foldLeft(nowMillis)((latest, point) => math.max(latest, point.atMillis))
    domain(points, end - spanMillis, end, minSpan)

  /** Splits the points where neighbours are further apart than a gap, so missing samples are never
    * drawn as data. A gap is at least 10 minutes, and a 40th of the window on long windows.
    */
  def runs(points: Vector[Point], domain: PlotDomain): Vector[Vector[Point]] =
    val gap = math.max(MinGapMillis, (domain.endMillis - domain.startMillis) / SpanSlices)
    val (done, last) = points.foldLeft((Vector.empty[Vector[Point]], Vector.empty[Point])) {
      case ((done, current), point) =>
        current.lastOption match
          case Some(previous) if point.atMillis - previous.atMillis > gap => (done :+ current, Vector(point))
          case _                                                          => (done, current :+ point)
    }
    if last.isEmpty then done else done :+ last

  /** The point closest in time to x, for the chart's touch readout. */
  def nearest(points: Vector[Point], domain: PlotDomain, x: Double, width: Double): Option[Point] =
    if !x.isFinite then None
    else points.minByOption(point => math.abs(domain.x(point.atMillis, width) - x))

  def clamp(value: Double, min: Double, max: Double): Double =
    if !value.isFinite then min else math.min(max, math.max(min, value))
