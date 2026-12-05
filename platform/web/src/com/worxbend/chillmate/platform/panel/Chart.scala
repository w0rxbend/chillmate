package com.worxbend.chillmate.platform.panel

import org.scalajs.dom
import scala.scalajs.js

/** One gauge over a window, with a crosshair and a tooltip that follow the pointer. */
private[panel] final case class ChartData(points: Vector[Point], gauge: Gauge, window: Window, nowMillis: Double)

private[panel] object Chart:
  private val Width: Double = 600d
  private val Height: Double = 220d
  private val Buckets: Int = 300
  private val GridFractions: Vector[Double] = Vector(0.25, 0.5, 0.75)

  def render(data: ChartData): dom.Element =
    val points = Series.downsample(data.points, Buckets)
    val domain = Plot.domain(points, data.nowMillis - data.window.spanMillis, data.nowMillis, data.gauge.scale.minSpan)
    val plotted = Plotted(points, domain, data)
    val plot = Html.append(Html.el("div", "chart-plot"), shape(plotted))
    val pointer = Pointer(Html.el("div", "chart-cross"), Html.el("div", "chart-dot"), Html.el("div", "chart-tip"))
    Html.append(plot, pointer.all*)
    follow(plot, pointer, plotted)
    Html.append(Html.el("div", "chart"), yLabels(domain, data.gauge), plot, xLabels(domain, data.window))

  /** The downsampled points, the range they map onto, and what they show. */
  private final case class Plotted(points: Vector[Point], domain: PlotDomain, data: ChartData)

  private final case class Pointer(cross: dom.Element, dot: dom.Element, tip: dom.Element):
    def all: Vector[dom.Element] = Vector(cross, dot, tip)

  private def path(css: String, d: String): dom.Element =
    Svg.el("path", "class" -> css, "d" -> d, "vector-effect" -> "non-scaling-stroke")

  private def shape(plotted: Plotted): dom.Element =
    val Plotted(points, domain, data) = plotted
    val root = Svg.el(
      "svg",
      "class" -> "chart-shape",
      "viewBox" -> s"0 0 $Width $Height",
      "preserveAspectRatio" -> "none",
      "role" -> "img",
      "aria-label" -> s"${data.gauge.label} over the last ${data.window.label}",
    )
    GridFractions.foreach { fraction =>
      val y = Plot.round(Height * fraction)
      root.appendChild(path("chart-grid", s"M0 $y L$Width $y"))
    }
    root.appendChild(Svg.el("path", "class" -> "chart-area", "d" -> Plot.area(points, domain, Width, Height)))
    root.appendChild(path("chart-line", Plot.line(points, domain, Width, Height)))
    root

  private def follow(plot: dom.Element, pointer: Pointer, plotted: Plotted): Unit =
    plot.addEventListener(
      "pointermove",
      (event: dom.PointerEvent) =>
        val box = plot.getBoundingClientRect()
        val x = if box.width <= 0 then 0d else (event.clientX - box.left) / box.width * Width
        Plot.nearest(plotted.points, plotted.domain, x, Width).foreach(point => show(pointer, point, plotted)),
    )
    plot.addEventListener("pointerleave", (_: dom.Event) => hide(pointer))

  private def show(pointer: Pointer, point: Point, plotted: Plotted): Unit =
    val Plotted(_, domain, data) = plotted
    val left = s"${Plot.round(domain.x(point.atMillis, Width) / Width * 100)}%"
    val top = s"${Plot.round(domain.y(point.value, Height) / Height * 100)}%"
    pointer.cross.setAttribute("style", s"left: $left")
    pointer.dot.setAttribute("style", s"left: $left; top: $top")
    pointer.tip.setAttribute("style", s"left: $left")
    val reading = s"${GaugeText.value(data.gauge, point.value)} ${data.gauge.unit}"
    pointer.tip.textContent = s"$reading, ${moment(point.atMillis, data.window)}"
    pointer.all.foreach(_.classList.add("shown"))

  private def hide(pointer: Pointer): Unit = pointer.all.foreach(_.classList.remove("shown"))

  private def yLabels(domain: PlotDomain, gauge: Gauge): dom.Element =
    Html.append(
      Html.el("div", "chart-y"),
      Html.text("span", "chart-label", s"${GaugeText.value(gauge, domain.high)} ${gauge.unit}"),
      Html.text("span", "chart-label", s"${GaugeText.value(gauge, domain.low)} ${gauge.unit}"),
    )

  private def xLabels(domain: PlotDomain, window: Window): dom.Element =
    Html.append(
      Html.el("div", "chart-x"),
      Html.text("span", "chart-label", moment(domain.startMillis, window)),
      Html.text("span", "chart-label", "now"),
    )

  /** A clock time for a short window, a day and a time for a week. */
  def moment(atMillis: Double, window: Window): String =
    val date = new js.Date(atMillis)
    window match
      case Window.Week => s"${DisplayText.day(date).split(' ').head.take(3)} ${DisplayText.clock(date)}"
      case Window.Hour => DisplayText.clock(date)
      case Window.Day  => DisplayText.clock(date)
