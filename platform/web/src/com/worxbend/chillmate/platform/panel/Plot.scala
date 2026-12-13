package com.worxbend.chillmate.platform.panel

/** The time and value range a chart maps onto its box. */
private[panel] final case class PlotDomain(startMillis: Double, endMillis: Double, low: Double, high: Double):
  def x(atMillis: Double, width: Double): Double =
    val span = endMillis - startMillis
    if width <= 0d || span <= 0d || !atMillis.isFinite || !span.isFinite then 0d
    else Plot.clamp((atMillis - startMillis) / span * width, 0d, width)

  /** Higher values sit nearer the top of the box. */
  def y(value: Double, height: Double): Double =
    val span = high - low
    if height <= 0d then 0d
    else if span <= 0d || !value.isFinite || !span.isFinite then height / 2
    else Plot.clamp(height - (value - low) / span * height, 0d, height)

/** Precomputed SVG path text and isolated single-point runs from one run-splitting pass. */
private[panel] final case class PlotPaths(line: String, area: String, singles: Vector[Point])

/** SVG path text for line charts. Coordinates are rounded to 0.1 so the markup stays short. */
private[panel] object Plot:
  private val MinGapMillis: Double = 600000d
  private val SpanSlices: Double = 40d

  /** The value range of the points, padded so a flat line sits mid-box. minSpan keeps small
    * wobbles from filling the whole height.
    */
  def domain(points: Vector[Point], startMillis: Double, endMillis: Double, minSpan: Double): PlotDomain =
    Series.stats(points) match
      case None => PlotDomain(startMillis, endMillis, 0d, 1d)
      case Some(stats) =>
        val pad = math.max(0d, minSpan - (stats.high - stats.low)) / 2
        PlotDomain(startMillis, endMillis, stats.low - pad, stats.high + pad)

  /** Line, area, and isolated single-point runs computed from one pass over the series. */
  def paths(points: Vector[Point], domain: PlotDomain, width: Double, height: Double): PlotPaths =
    val segments = runs(points, domain)
    PlotPaths(
      lineFromRuns(segments, domain, width, height),
      areaFromRuns(segments, domain, width, height),
      segments.collect { case Vector(single) => single },
    )

  /** The line, broken wherever samples are missing, so a gap is never drawn as data. */
  def line(points: Vector[Point], domain: PlotDomain, width: Double, height: Double): String =
    lineFromRuns(runs(points, domain), domain, width, height)

  /** Each run of the line closed down to the bottom edge, for a soft fill under it. */
  def area(points: Vector[Point], domain: PlotDomain, width: Double, height: Double): String =
    areaFromRuns(runs(points, domain), domain, width, height)

  /** Splits the points where two neighbours are further apart than a gap. A gap is at least
    * MinGapMillis, and wider on long windows, so it stays wider than a downsampling slice.
    */
  def runs(points: Vector[Point], domain: PlotDomain): Vector[Vector[Point]] =
    val gap = math.max(MinGapMillis, (domain.endMillis - domain.startMillis) / SpanSlices)
    val finished = Vector.newBuilder[Vector[Point]]
    var current = Vector.newBuilder[Point]
    var previous = Option.empty[Point]
    points.foreach { point =>
      if previous.exists(last => !(point.atMillis - last.atMillis <= gap)) then
        finished += current.result()
        current = Vector.newBuilder[Point]
      current += point
      previous = Some(point)
    }
    if previous.isDefined then finished += current.result()
    finished.result()

  private def lineFromRuns(segments: Vector[Vector[Point]], domain: PlotDomain, width: Double, height: Double): String =
    segments.map(run => runLine(run, domain, width, height)).mkString(" ")

  private def areaFromRuns(segments: Vector[Vector[Point]], domain: PlotDomain, width: Double, height: Double): String =
    segments
      .flatMap { run =>
        for
          first <- run.headOption
          last <- run.lastOption
        yield
          val firstX = round(domain.x(first.atMillis, width))
          val lastX = round(domain.x(last.atMillis, width))
          s"${runLine(run, domain, width, height)} L$lastX ${round(height)} L$firstX ${round(height)} Z"
      }
      .mkString(" ")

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

  def clamp(value: Double, min: Double, max: Double): Double =
    if !value.isFinite then min else math.min(max, math.max(min, value))

  def round(value: Double): String =
    val tenths = math.rint(value * 10) / 10
    GaugeText.number(tenths)

/** A watch-style ring: an open arc of SweepDegrees with its gap at the bottom. */
private[panel] object Arc:
  val SweepDegrees: Double = 270d
  private val StartDegrees: Double = 135d

  /** The arc from the start of the ring to fraction of the way round. */
  def path(centre: Double, radius: Double, fraction: Double): String =
    val clamped = Plot.clamp(fraction, 0d, 1d)
    val endDegrees = StartDegrees + SweepDegrees * clamped
    val (startX, startY) = pointAt(centre, radius, StartDegrees)
    val (endX, endY) = pointAt(centre, radius, endDegrees)
    val largeArc = if SweepDegrees * clamped > 180 then 1 else 0
    s"M${Plot.round(startX)} ${Plot.round(startY)} A${Plot.round(radius)} ${Plot.round(radius)} 0 $largeArc 1 " +
      s"${Plot.round(endX)} ${Plot.round(endY)}"

  private def pointAt(centre: Double, radius: Double, degrees: Double): (Double, Double) =
    val radians = math.toRadians(degrees)
    (centre + radius * math.cos(radians), centre + radius * math.sin(radians))
