package com.worxbend.chillmate.platform.panel

import org.scalajs.dom

/** The ring gauge and the sparkline, drawn as SVG. Their numbers are HTML text beside the shape. */
private[panel] object Visuals:
  private val RingBox: Double = 100d
  private val RingRadius: Double = 42d
  private val TrendWidth: Double = 300d
  private val TrendHeight: Double = 64d

  /** A watch-style ring with the value and unit in its middle and the gauge name under it.
    * It is built from spans, so it is valid inside a card button.
    */
  def ring(css: String, gauge: Gauge, value: Option[Double]): dom.Element =
    val centre = RingBox / 2
    val shape = Svg.el("svg", "class" -> "ring-shape", "viewBox" -> s"0 0 $RingBox $RingBox", "aria-hidden" -> "true")
    shape.appendChild(Svg.el("path", "class" -> "ring-track", "d" -> Arc.path(centre, RingRadius, 1d)))
    value.foreach { reading =>
      val fraction = math.max(gauge.scale.fraction(reading), MinimumArc)
      shape.appendChild(Svg.el("path", "class" -> "ring-value", "d" -> Arc.path(centre, RingRadius, fraction)))
    }
    val middle = Html.append(
      Html.el("span", "ring-middle"),
      Html.text("span", "ring-number", value.fold("–")(GaugeText.value(gauge, _))),
      Html.text("span", "ring-unit", gauge.unit),
    )
    val holder = Html.append(Html.el("span", "ring-holder"), shape, middle)
    Html.append(Html.el("span", s"ring $css"), holder, Html.text("span", "ring-name", gauge.label))

  /** A small arc stays visible at the bottom of the scale, so a value never reads as missing. */
  private val MinimumArc: Double = 0.02

  /** A temperature line over the window, with a soft fill under it. Empty when there are no points. */
  def trend(points: Vector[Point], startMillis: Double, endMillis: Double): dom.Element =
    val shape = trendSvg()
    if points.length > 1 then appendTrendPaths(shape, points, startMillis, endMillis)
    shape

  private def trendSvg(): dom.Element =
    Svg.el(
      "svg",
      "class" -> "trend",
      "viewBox" -> s"0 0 $TrendWidth $TrendHeight",
      "preserveAspectRatio" -> "none",
      "aria-hidden" -> "true",
    )

  private def appendTrendPaths(shape: dom.Element, points: Vector[Point], startMillis: Double, endMillis: Double): Unit =
    val domain = Plot.domain(points, startMillis, endMillis, Gauge.Temperature.scale.minSpan)
    val computed = Plot.paths(points, domain, TrendWidth, TrendHeight)
    shape.appendChild(Svg.el("path", "class" -> "trend-area", "d" -> computed.area))
    shape.appendChild(Svg.el("path", "class" -> "trend-line", "d" -> computed.line, "vector-effect" -> "non-scaling-stroke"))
