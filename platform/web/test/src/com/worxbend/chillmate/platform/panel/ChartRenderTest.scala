package com.worxbend.chillmate.platform.panel

import PanelTestSupport.*
import scala.scalajs.js
import utest.*

object ChartRenderTest extends TestSuite:
  val tests: Tests = Tests {
    test("Chart.render adds SVG circle markers for isolated single-point runs") {
      withFakeDom() {
        val points = Vector(Point(Now - 3600000d, 20d), Point(Now - 3540000d, 20.5), Point(Now, 22d))
        val root = Chart.render(ChartData(points, Gauge.Temperature, Window.Hour, Now)).asInstanceOf[FakeNode]
        val circles = root.findAll(_.tag == "circle")
        assert(circles.length == 1)
        assert(circles.headOption.flatMap(_.attrs.get("class")) == Some("chart-point"))
        assert(circles.headOption.flatMap(_.attrs.get("cx")) == Some("600"))
      }
    }

    test("Chart.render hides pointer overlay on pointercancel as well as pointerleave") {
      withFakeDom() {
        val start = Now - Window.Hour.spanMillis
        val points = Vector(Point(start, 20d), Point(Now, 22d))
        val chart = ChartData(points, Gauge.Temperature, Window.Hour, Now)
        val root = Chart.render(chart).asInstanceOf[FakeNode]
        val plot = root.findAll(_.attrs.get("class").contains("chart-plot")).head
        val cross = root.findAll(_.attrs.get("class").contains("chart-cross")).head
        val dot = root.findAll(_.attrs.get("class").contains("chart-dot")).head
        val tip = root.findAll(_.attrs.get("class").contains("chart-tip")).head
        val overlay = Vector(cross, dot, tip)

        plot.dispatch("pointermove", js.Dynamic.literal(clientX = 600d))
        assert(overlay.forall(_.classList.contains("shown")))
        assert(cross.attrs.get("style") == Some("left: 100%"))
        assert(dot.attrs.get("style") == Some("left: 100%; top: 0%"))
        assert(tip.attrs.get("style") == Some("left: 100%"))
        assert(tip.textContent == s"22.0 °C, ${Chart.moment(Now, Window.Hour)}")

        plot.dispatch("pointerleave", js.Dynamic.literal())
        assert(overlay.forall(node => !node.classList.contains("shown")))

        plot.dispatch("pointermove", js.Dynamic.literal(clientX = 0d))
        assert(overlay.forall(_.classList.contains("shown")))
        assert(cross.attrs.get("style") == Some("left: 0%"))
        assert(dot.attrs.get("style") == Some("left: 0%; top: 100%"))
        assert(tip.attrs.get("style") == Some("left: 0%"))
        assert(tip.textContent == s"20.0 °C, ${Chart.moment(start, Window.Hour)}")

        plot.dispatch("pointercancel", js.Dynamic.literal())
        assert(overlay.forall(node => !node.classList.contains("shown")))
      }
    }

    test("Chart.render falls back to x = 0 when plot rect width is non-positive") {
      withFakeDom() {
        val start = Now - Window.Hour.spanMillis
        val points = Vector(Point(start, 20d), Point(Now, 22d))
        val root = Chart.render(ChartData(points, Gauge.Temperature, Window.Hour, Now)).asInstanceOf[FakeNode]
        val plot = root.findAll(_.attrs.get("class").contains("chart-plot")).head
        val cross = root.findAll(_.attrs.get("class").contains("chart-cross")).head
        val dot = root.findAll(_.attrs.get("class").contains("chart-dot")).head
        val tip = root.findAll(_.attrs.get("class").contains("chart-tip")).head

        Vector(0d, -25d).foreach { badWidth =>
          plot.rectWidth = badWidth
          plot.dispatch("pointermove", js.Dynamic.literal(clientX = 550d))
          assert(cross.classList.contains("shown"))
          assert(cross.attrs.get("style") == Some("left: 0%"))
          assert(dot.attrs.get("style") == Some("left: 0%; top: 100%"))
          assert(tip.textContent == s"20.0 °C, ${Chart.moment(start, Window.Hour)}")
        }
      }
    }

    test("Chart.render builds SVG grid lines, aria-label, and y/x axis labels") {
      withFakeDom() {
        val start = Now - Window.Hour.spanMillis
        val points = Vector(Point(start, 20d), Point(Now, 22d))
        val root = Chart.render(ChartData(points, Gauge.Temperature, Window.Hour, Now)).asInstanceOf[FakeNode]

        val svg = root.findAll(_.tag == "svg").head
        assert(svg.attrs.get("class") == Some("chart-shape"))
        assert(svg.attrs.get("viewBox") == Some("0 0 600 220"))
        assert(svg.attrs.get("role") == Some("img"))
        assert(svg.attrs.get("aria-label") == Some("Temperature over the last 1 hour"))

        val gridLines = svg.findAll(_.attrs.get("class").contains("chart-grid"))
        assert(gridLines.map(_.attrs.get("d")) == Vector(Some("M0 55 L600 55"), Some("M0 110 L600 110"), Some("M0 165 L600 165")))
        assert(gridLines.forall(_.attrs.get("vector-effect") == Some("non-scaling-stroke")))

        val yLabels = root.findAll(_.attrs.get("class").contains("chart-y")).head.findAll(_.attrs.get("class").contains("chart-label"))
        assert(yLabels.map(_.textContent) == Vector("22.0 °C", "20.0 °C"))

        val xLabels = root.findAll(_.attrs.get("class").contains("chart-x")).head.findAll(_.attrs.get("class").contains("chart-label"))
        assert(xLabels.map(_.textContent) == Vector(Chart.moment(start, Window.Hour), "now"))
      }
    }

    test("Visuals.ring omits value arc for None and non-finite inputs and clamps finite lows to MinimumArc") {
      withFakeDom() {
        Vector(None, Some(Double.NaN), Some(Double.PositiveInfinity), Some(Double.NegativeInfinity)).foreach { missing =>
          val ring = Visuals.ring("ring-large", Gauge.Temperature, missing).asInstanceOf[FakeNode]
          assert(ring.findAll(_.attrs.get("class").contains("ring-track")).length == 1)
          assert(ring.findAll(_.attrs.get("class").contains("ring-value")).isEmpty)
          assert(ring.findAll(_.attrs.get("class").contains("ring-number")).head.textContent == "–")
          assert(ring.findAll(_.attrs.get("class").contains("ring-unit")).head.textContent == "°C")
          assert(ring.findAll(_.attrs.get("class").contains("ring-name")).head.textContent == "Temperature")
        }

        val belowLow = Visuals.ring("ring-large", Gauge.Temperature, Some(5d)).asInstanceOf[FakeNode]
        val belowArc = belowLow.findAll(_.attrs.get("class").contains("ring-value"))
        assert(belowArc.length == 1)
        assert(belowArc.head.attrs.get("d") == Some(Arc.path(50d, 42d, 0.02)))
        assert(belowLow.findAll(_.attrs.get("class").contains("ring-number")).head.textContent == "5.0")

        val midpoint = Visuals.ring("ring-large", Gauge.Humidity, Some(50d)).asInstanceOf[FakeNode]
        val midArc = midpoint.findAll(_.attrs.get("class").contains("ring-value"))
        assert(midArc.length == 1)
        assert(midArc.head.attrs.get("d") == Some(Arc.path(50d, 42d, 0.5)))
        assert(midpoint.findAll(_.attrs.get("class").contains("ring-number")).head.textContent == "50")
      }
    }

    test("Visuals.trend keeps empty SVG for no points, renders markers for isolated points, and handles future skew") {
      withFakeDom() {
        val empty = Visuals.trend(Vector.empty, Now, Window.Day.spanMillis).asInstanceOf[FakeNode]
        assert(empty.tag == "svg")
        assert(empty.children.isEmpty)

        val single = Visuals.trend(Vector(Point(Now + 120000d, 21d)), Now, Window.Day.spanMillis).asInstanceOf[FakeNode]
        val singlePaths = single.findAll(_.tag == "path")
        val singleCircles = single.findAll(_.tag == "circle")
        assert(singlePaths.length == 2)
        assert(singleCircles.length == 1)
        assert(singleCircles.headOption.flatMap(_.attrs.get("class")) == Some("trend-point"))
        assert(singleCircles.headOption.flatMap(_.attrs.get("cx")) == Some("300"))

        val connected = Visuals
          .trend(Vector(Point(Now - 60000d, 20d), Point(Now, 21d)), Now, Window.Day.spanMillis)
          .asInstanceOf[FakeNode]
        assert(connected.findAll(_.tag == "path").length == 2)
        assert(connected.findAll(_.tag == "circle").isEmpty)
      }
    }

    test("RoomCard computes 24 h low and high from raw un-downsampled trend points") {
      withFakeDom() {
        val start = Now - Window.Day.spanMillis
        val step = Window.Day.spanMillis / 192d
        // 192 points (> 96 buckets): two points per bucket; spike 12.0 paired with 22.0 and 30.0 paired with 20.0
        val rawTrend = (0 until 192).iterator.map { i =>
          val value = i match
            case 20 => 12.0
            case 21 => 22.0
            case 80 => 30.0
            case 81 => 20.0
            case _  => 21.0
          Point(start + i * step, value)
        }.toVector
        val downsampledStats = Series.stats(Series.downsample(rawTrend, 96))
        assert(downsampledStats.exists(s => s.low > 12.0 && s.high < 30.0))

        val hall = room("hall", temperature = 21.0, ageSeconds = 10d)
        val cardData = CardData(hall, "#338ced", rawTrend, Now)
        val buttonCard = RoomCard.button(cardData, () => ()).asInstanceOf[FakeNode]
        val panelCard = RoomCard.panel(cardData).asInstanceOf[FakeNode]

        val buttonRange = buttonCard.findAll(_.attrs.get("class").contains("trend-range")).headOption.map(_.textContent)
        val panelRange = panelCard.findAll(_.attrs.get("class").contains("trend-range")).headOption.map(_.textContent)
        assert(buttonRange == Some("24 h low 12.0°, high 30.0°"))
        assert(panelRange == Some("24 h low 12.0°, high 30.0°"))
      }
    }
  }
