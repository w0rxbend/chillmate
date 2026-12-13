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
        val points = Vector(Point(Now - 60000d, 20d), Point(Now, 21d))
        val root = Chart.render(ChartData(points, Gauge.Temperature, Window.Hour, Now)).asInstanceOf[FakeNode]
        val plot = root.findAll(_.attrs.get("class").contains("chart-plot")).headOption
        val tip = root.findAll(_.attrs.get("class").contains("chart-tip")).headOption
        assert(plot.isDefined && tip.isDefined)

        plot.foreach(_.dispatch("pointermove", js.Dynamic.literal(clientX = 600d)))
        assert(tip.exists(_.classList.contains("shown")))

        plot.foreach(_.dispatch("pointercancel", js.Dynamic.literal()))
        assert(tip.exists(node => !node.classList.contains("shown")))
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
