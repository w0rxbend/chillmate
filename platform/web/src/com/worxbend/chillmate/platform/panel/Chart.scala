package com.worxbend.chillmate.platform.panel

import org.scalajs.dom
import scala.scalajs.js

/** One gauge over a window, with a crosshair and a tooltip that follow the pointer. */
private[panel] final case class ChartData(points: Vector[Point], gauge: Gauge, window: Window, nowMillis: Double)

private[panel] object Chart:
  private val Width: Double = 600d
  private val Height: Double = 220d
  private val Buckets: Int = 300
  private val PointRadius: String = "3"
  private val ChartSeriesStyle: SeriesStyle = SeriesStyle("chart", Width, Height, PointRadius)
  private val GridFractions: Vector[Double] = Vector(0.25, 0.5, 0.75)

  def render(chart: ChartData): dom.Element =
    val points = Series.downsample(chart.points, Buckets)
    val domain = domainFor(points, chart)
    val plotted = Plotted(points, domain, chart)
    val plot = Html.append(Html.el("div", "chart-plot"), shape(plotted))
    val pointer = Pointer(Html.el("div", "chart-cross"), Html.el("div", "chart-dot"), Html.el("div", "chart-tip"))
    Html.add(plot, pointer.all*)
    follow(plot, pointer, plotted)
    Html.append(Html.el("div", "chart"), yLabels(domain, chart.gauge), plot, xLabels(domain, chart.window))

  /** Keeps samples past the client clock inside the window instead of skewing off the right edge. */
  private[panel] def domainFor(points: Vector[Point], chart: ChartData): PlotDomain =
    Plot.windowDomain(points, chart.nowMillis, chart.window.spanMillis, chart.gauge.scale.minSpan)

  /** The downsampled points, the range they map onto, and what they show. */
  private final case class Plotted(points: Vector[Point], domain: PlotDomain, chart: ChartData)

  private final case class Pointer(cross: dom.Element, dot: dom.Element, tip: dom.Element):
    def all: Vector[dom.Element] = Vector(cross, dot, tip)

  private def addGridLines(root: dom.Element): Unit =
    GridFractions.foreach { fraction =>
      val y = Plot.round(Height * fraction)
      Html.add(
        root,
        Svg.el("path", "class" -> "chart-grid", "d" -> s"M0 $y L$Width $y", "vector-effect" -> "non-scaling-stroke"),
      )
    }

  private def shape(plotted: Plotted): dom.Element =
    val Plotted(points, domain, chart) = plotted
    val root = Svg.el(
      "svg",
      "class" -> "chart-shape",
      "viewBox" -> s"0 0 $Width $Height",
      "preserveAspectRatio" -> "none",
      "role" -> "img",
      "aria-label" -> s"${chart.gauge.label} over the last ${chart.window.label}",
    )
    addGridLines(root)
    Svg.appendSeries(root, points, domain, ChartSeriesStyle)
    root

  private def follow(plot: dom.Element, pointer: Pointer, plotted: Plotted): Unit =
    plot.addEventListener(
      "pointermove",
      (event: dom.PointerEvent) =>
        val box = plot.getBoundingClientRect()
        val x = if box.width <= 0 then 0d else Plot.clamp((event.clientX - box.left) / box.width * Width, 0d, Width)
        Plot.nearest(plotted.points, plotted.domain, x, Width).foreach(point => show(pointer, point, plotted)),
    )
    val onHide: js.Function1[dom.Event, Unit] = (_: dom.Event) => hide(pointer)
    plot.addEventListener("pointerleave", onHide)
    plot.addEventListener("pointercancel", onHide)

  private def show(pointer: Pointer, point: Point, plotted: Plotted): Unit =
    val Plotted(_, domain, chart) = plotted
    val left = s"${Plot.round(domain.x(point.atMillis, Width) / Width * 100)}%"
    val top = s"${Plot.round(domain.y(point.value, Height) / Height * 100)}%"
    pointer.cross.setAttribute("style", s"left: $left")
    pointer.dot.setAttribute("style", s"left: $left; top: $top")
    pointer.tip.setAttribute("style", s"left: $left")
    val reading = s"${GaugeText.value(chart.gauge, point.value)} ${chart.gauge.unit}"
    pointer.tip.textContent = s"$reading, ${moment(point.atMillis, chart.window)}"
    pointer.all.foreach(_.classList.add("shown"))

  private def hide(pointer: Pointer): Unit = pointer.all.foreach(_.classList.remove("shown"))

  private def yLabels(domain: PlotDomain, gauge: Gauge): dom.Element =
    Html.append(
      Html.el("div", "chart-y"),
      label(s"${GaugeText.value(gauge, domain.high)} ${gauge.unit}"),
      label(s"${GaugeText.value(gauge, domain.low)} ${gauge.unit}"),
    )

  private def xLabels(domain: PlotDomain, window: Window): dom.Element =
    Html.append(
      Html.el("div", "chart-x"),
      label(moment(domain.startMillis, window)),
      label("now"),
    )

  private def label(text: String): dom.Element = Html.spanText("chart-label", text)

  /** A clock time for a short window, a day and a time for a week. */
  def moment(atMillis: Double, window: Window): String = DisplayText.moment(atMillis, window)
