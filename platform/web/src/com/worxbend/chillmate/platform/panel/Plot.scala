package com.worxbend.chillmate.platform.panel

/** The time and value range a chart maps onto its box. */
private[panel] final case class PlotDomain(startMillis: Double, endMillis: Double, low: Double, high: Double):
  def x(atMillis: Double, width: Double): Double =
    val span = endMillis - startMillis
    if span <= 0 then 0d else (atMillis - startMillis) / span * width

  /** Higher values sit nearer the top of the box. */
  def y(value: Double, height: Double): Double =
    val span = high - low
    if span <= 0 then height / 2 else height - (value - low) / span * height

/** SVG path text for line charts. Coordinates are rounded to 0.1 so the markup stays short. */
private[panel] object Plot:
  /** The value range of the points, padded so a flat line sits mid-box. minSpan keeps small
    * wobbles from filling the whole height.
    */
  def domain(points: Vector[Point], startMillis: Double, endMillis: Double, minSpan: Double): PlotDomain =
    Series.stats(points) match
      case None => PlotDomain(startMillis, endMillis, 0d, 1d)
      case Some(stats) =>
        val pad = math.max(0d, minSpan - (stats.high - stats.low)) / 2
        PlotDomain(startMillis, endMillis, stats.low - pad, stats.high + pad)

  /** The line, broken wherever samples are missing, so a gap is never drawn as data. */
  def line(points: Vector[Point], domain: PlotDomain, width: Double, height: Double): String =
    runs(points, domain).map(run => runLine(run, domain, width, height)).mkString(" ")

  /** Each run of the line closed down to the bottom edge, for a soft fill under it. */
  def area(points: Vector[Point], domain: PlotDomain, width: Double, height: Double): String =
    runs(points, domain)
      .map { run =>
        val first = round(domain.x(run.head.atMillis, width))
        val last = round(domain.x(run.last.atMillis, width))
        s"${runLine(run, domain, width, height)} L$last ${round(height)} L$first ${round(height)} Z"
      }
      .mkString(" ")

  /** Splits the points where two neighbours are further apart than a gap. A gap is at least
    * MinGapMillis, and wider on long windows, so it stays wider than a downsampling slice.
    */
  def runs(points: Vector[Point], domain: PlotDomain): Vector[Vector[Point]] =
    val MinGapMillis = 600000d
    val SpanSlices = 40d
    val gap = math.max(MinGapMillis, (domain.endMillis - domain.startMillis) / SpanSlices)
    points.foldLeft(Vector.empty[Vector[Point]]) { (done, point) =>
      done.lastOption match
        case Some(run) if point.atMillis - run.last.atMillis <= gap => done.init :+ (run :+ point)
        case _                                                      => done :+ Vector(point)
    }

  private def runLine(run: Vector[Point], domain: PlotDomain, width: Double, height: Double): String =
    run.zipWithIndex
      .map { (point, index) =>
        val command = if index == 0 then "M" else "L"
        s"$command${round(domain.x(point.atMillis, width))} ${round(domain.y(point.value, height))}"
      }
      .mkString(" ")

  /** The point closest in time to x, for the chart's hover. */
  def nearest(points: Vector[Point], domain: PlotDomain, x: Double, width: Double): Option[Point] =
    points.minByOption(point => math.abs(domain.x(point.atMillis, width) - x))

  def round(value: Double): String =
    val tenths = math.rint(value * 10) / 10
    GaugeText.number(tenths)

/** A watch-style ring: an open arc of SweepDegrees with its gap at the bottom. */
private[panel] object Arc:
  val SweepDegrees: Double = 270d
  private val StartDegrees: Double = 135d

  /** The arc from the start of the ring to fraction of the way round. */
  def path(centre: Double, radius: Double, fraction: Double): String =
    val clamped = math.min(1d, math.max(0d, fraction))
    val endDegrees = StartDegrees + SweepDegrees * clamped
    val (startX, startY) = pointAt(centre, radius, StartDegrees)
    val (endX, endY) = pointAt(centre, radius, endDegrees)
    val largeArc = if SweepDegrees * clamped > 180 then 1 else 0
    s"M${Plot.round(startX)} ${Plot.round(startY)} A${Plot.round(radius)} ${Plot.round(radius)} 0 $largeArc 1 " +
      s"${Plot.round(endX)} ${Plot.round(endY)}"

  private def pointAt(centre: Double, radius: Double, degrees: Double): (Double, Double) =
    val radians = math.toRadians(degrees)
    (centre + radius * math.cos(radians), centre + radius * math.sin(radians))
