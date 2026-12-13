package com.worxbend.chillmate.platform.panel

/** The time and value range a chart maps onto its box. */
private[panel] final case class PlotDomain(startMillis: Double, endMillis: Double, low: Double, high: Double):
  def x(atMillis: Double, width: Double): Double =
    val span = endMillis - startMillis
    if !width.isFinite || width <= 0d || !span.isFinite || span <= 0d || !atMillis.isFinite then 0d
    else Plot.clamp((atMillis - startMillis) / span * width, 0d, width)

  /** Higher values sit nearer the top of the box. */
  def y(value: Double, height: Double): Double =
    val span = high - low
    if !height.isFinite || height <= 0d then 0d
    else if !span.isFinite || span <= 0d || !value.isFinite then height / 2
    else Plot.clamp(height - (value - low) / span * height, 0d, height)

/** Precomputed SVG path text and isolated single-point runs from one run-splitting pass. */
private[panel] final case class PlotPaths(line: String, area: String, singles: Vector[Point])

/** SVG path text for line charts. Coordinates are rounded to 0.1 so the markup stays short. */
private[panel] object Plot:
  private val MinGapMillis: Double = 600000d
  private val SpanSlices: Double = 40d

  private final case class PlotViewport(domain: PlotDomain, width: Double, height: Double):
    def x(atMillis: Double): String = round(domain.x(atMillis, width))

    def y(value: Double): String = round(domain.y(value, height))

    def bottom: String = round(height)

  /** The value range of the points, padded so a flat line sits mid-box. minSpan keeps small
    * wobbles from filling the whole height.
    */
  def domain(points: Vector[Point], startMillis: Double, endMillis: Double, minSpan: Double): PlotDomain =
    Series.stats(points) match
      case None => PlotDomain(startMillis, endMillis, 0d, 1d)
      case Some(stats) =>
        val pad = math.max(0d, minSpan - (stats.high - stats.low)) / 2
        PlotDomain(startMillis, endMillis, stats.low - pad, stats.high + pad)

  /** Keeps samples past the client clock inside the window instead of skewing off the right edge. */
  def windowDomain(points: Vector[Point], nowMillis: Double, spanMillis: Double, minSpan: Double): PlotDomain =
    val endMillis = points.foldLeft(nowMillis) { (latest, point) =>
      if !point.atMillis.isFinite then latest
      else if !latest.isFinite then point.atMillis
      else math.max(latest, point.atMillis)
    }
    domain(points, endMillis - spanMillis, endMillis, minSpan)

  /** Line, area, and isolated single-point runs computed from one pass over the series. */
  def paths(points: Vector[Point], domain: PlotDomain, width: Double, height: Double): PlotPaths =
    val viewport = PlotViewport(domain, width, height)
    val lineBuilder = new StringBuilder
    val areaBuilder = new StringBuilder
    val singles = Vector.newBuilder[Point]
    runs(points, domain).foreach { run =>
      for
        first <- run.headOption
        last <- run.lastOption
      do
        val segment = runLine(run, viewport)
        appendSegment(lineBuilder, segment)
        appendSegment(areaBuilder, closeArea(segment, first, last, viewport))
        if run.length == 1 then singles += first
    }
    PlotPaths(lineBuilder.result(), areaBuilder.result(), singles.result())

  /** The line, broken wherever samples are missing, so a gap is never drawn as data. */
  def line(points: Vector[Point], domain: PlotDomain, width: Double, height: Double): String =
    paths(points, domain, width, height).line

  /** Each run of the line closed down to the bottom edge, for a soft fill under it. */
  def area(points: Vector[Point], domain: PlotDomain, width: Double, height: Double): String =
    paths(points, domain, width, height).area

  /** Splits the points where two neighbours are further apart than a gap. A gap is at least
    * MinGapMillis, and wider on long windows, so it stays wider than a downsampling slice.
    */
  def runs(points: Vector[Point], domain: PlotDomain): Vector[Vector[Point]] =
    val rawGap = (domain.endMillis - domain.startMillis) / SpanSlices
    val gap = if rawGap.isFinite then math.max(MinGapMillis, rawGap) else MinGapMillis
    val (completed, current) = points.foldLeft((List.empty[Vector[Point]], List.empty[Point])) {
      case ((done, Nil), point) => (done, point :: Nil)
      case ((done, prev :: rest), point) =>
        if isGap(prev, point, gap) then ((prev :: rest).reverse.toVector :: done, point :: Nil)
        else (done, point :: prev :: rest)
    }
    val all = if current.isEmpty then completed else current.reverse.toVector :: completed
    all.reverse.toVector

  /** Treats non-finite deltas (such as NaN) as gaps rather than silently connecting them. */
  private def isGap(prev: Point, next: Point, gap: Double): Boolean =
    !(next.atMillis - prev.atMillis <= gap)

  private def appendSegment(builder: StringBuilder, segment: String): Unit =
    if builder.nonEmpty then builder.append(' ')
    val _ = builder.append(segment)

  private def closeArea(linePath: String, first: Point, last: Point, viewport: PlotViewport): String =
    val lastX = viewport.x(last.atMillis)
    val firstX = viewport.x(first.atMillis)
    s"$linePath L$lastX ${viewport.bottom} L$firstX ${viewport.bottom} Z"

  private def runLine(run: Vector[Point], viewport: PlotViewport): String =
    run.iterator.zipWithIndex
      .map { (point, index) =>
        val command = if index == 0 then "M" else "L"
        s"$command${viewport.x(point.atMillis)} ${viewport.y(point.value)}"
      }
      .mkString(" ")

  /** The point closest in time to x, for the chart's hover. */
  def nearest(points: Vector[Point], domain: PlotDomain, x: Double, width: Double): Option[Point] =
    if !x.isFinite then None
    else points.minByOption(point => math.abs(domain.x(point.atMillis, width) - x))

  def clamp(value: Double, min: Double, max: Double): Double =
    if !value.isFinite then min else math.min(max, math.max(min, value))

  def round(value: Double): String =
    val tenths = math.rint(value * 10) / 10
    GaugeText.number(tenths)
