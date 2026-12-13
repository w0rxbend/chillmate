package com.worxbend.chillmate.platform.panel

import scala.scalajs.js
import utest.*

object ChartRenderTest extends TestSuite:
  private val Now: Double = 1_800_000_000_000d

  private class FakeClassList extends js.Object:
    val classes = js.Array[String]()

    def add(name: String): Unit =
      if !classes.contains(name) then
        val _ = classes.push(name)

    def remove(name: String): Unit =
      val idx = classes.indexOf(name)
      if idx >= 0 then
        val _ = classes.splice(idx, 1)

  private class FakeNode(val tag: String) extends js.Object:
    val attrs = js.Dictionary.empty[String]
    val children = js.Array[FakeNode]()
    val listeners = js.Dictionary.empty[js.Array[js.Function1[js.Any, Unit]]]
    val classList = new FakeClassList()
    var textContent: String = ""

    def setAttribute(name: String, value: String): Unit =
      attrs(name) = value

    def appendChild(child: FakeNode): FakeNode =
      val _ = children.push(child)
      child

    def addEventListener(eventType: String, listener: js.Function1[js.Any, Unit]): Unit =
      val bucket = listeners.getOrElseUpdate(eventType, js.Array())
      val _ = bucket.push(listener)

    def getBoundingClientRect(): js.Dynamic =
      js.Dynamic.literal(left = 0d, width = 600d)

    def dispatch(eventType: String, event: js.Any): Unit =
      listeners.get(eventType).foreach(_.foreach(fn => fn(event)))

    def findAll(predicate: FakeNode => Boolean): Vector[FakeNode] =
      val self = if predicate(this) then Vector(this) else Vector.empty
      self ++ children.toVector.flatMap(_.findAll(predicate))

  private def withFakeDom(body: => Unit): Unit =
    val globalThis = js.Dynamic.global.globalThis
    val prevDoc = globalThis.document
    globalThis.document = js.Dynamic.literal(
      createElement = (tag: String) => new FakeNode(tag),
      createElementNS = (_: String, tag: String) => new FakeNode(tag),
    )
    try body
    finally globalThis.document = prevDoc

  val tests: Tests = Tests {
    test("Chart.render adds SVG circle markers for isolated single-point runs") {
      withFakeDom {
        val points = Vector(Point(Now - 3600000d, 20d), Point(Now - 3540000d, 20.5), Point(Now, 22d))
        val root = Chart.render(ChartData(points, Gauge.Temperature, Window.Hour, Now)).asInstanceOf[FakeNode]
        val circles = root.findAll(_.tag == "circle")
        assert(circles.length == 1)
        assert(circles.headOption.flatMap(_.attrs.get("class")) == Some("chart-point"))
        assert(circles.headOption.flatMap(_.attrs.get("cx")) == Some("600"))
      }
    }

    test("Chart.render hides pointer overlay on pointercancel as well as pointerleave") {
      withFakeDom {
        val points = Vector(Point(Now - 60000d, 20d), Point(Now, 21d))
        val root = Chart.render(ChartData(points, Gauge.Temperature, Window.Hour, Now)).asInstanceOf[FakeNode]
        val plot = root.findAll(_.attrs.get("class").contains("chart-plot")).headOption
        val tip = root.findAll(_.attrs.get("class").contains("chart-tip")).headOption
        assert(plot.isDefined && tip.isDefined)

        plot.foreach(_.dispatch("pointermove", js.Dynamic.literal(clientX = 600d)))
        assert(tip.exists(_.classList.classes.contains("shown")))

        plot.foreach(_.dispatch("pointercancel", js.Dynamic.literal()))
        assert(tip.exists(node => !node.classList.classes.contains("shown")))
      }
    }

    test("Visuals.trend keeps empty SVG for no points, renders markers for isolated points, and handles future skew") {
      withFakeDom {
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
  }
