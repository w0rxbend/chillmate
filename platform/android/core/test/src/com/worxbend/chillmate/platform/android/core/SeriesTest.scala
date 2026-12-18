package com.worxbend.chillmate.platform.android.core

import wvlet.uni.test.UniTest

class SeriesTest extends UniTest:
  test("of sorts by time and drops unreadable times") {
    val rows = Vector(
      SampleRow("m", 2, "2026-12-02T15:05:00Z"),
      SampleRow("m", 1, "2026-12-02T15:04:00Z"),
      SampleRow("m", 9, "garbage"),
    )
    assert(Series.of(rows).map(_.value) == Vector(1d, 2d))
  }

  test("downsample keeps short series and averages long ones into buckets") {
    val short = Vector(Point(0, 1), Point(10, 2))
    assert(Series.downsample(short, 10) == short)
    val long = (0 until 100).toVector.map(i => Point(i.toLong * 1000L, i.toDouble))
    val down = Series.downsample(long, 10)
    assert(down.length == 10)
    assert(down.head.value == 4.5)
    assert(down.last.value > 90)
    assert(down.map(_.atMillis) == down.map(_.atMillis).sorted)
  }

  test("downsample leaves a gap where a slice has no samples") {
    val points = Vector(Point(0, 1), Point(1, 1), Point(99, 5), Point(100, 5))
    val down = Series.downsample(points, 3)
    assert(down.length == 2)
    assert(down.map(_.value) == Vector(1d, 5d))
  }

  test("downsample of nothing, or into no buckets, gives the finite input") {
    assert(Series.downsample(Vector.empty, 5) == Vector.empty)
    assert(Series.downsample(Vector(Point(0, Double.NaN), Point(1, 2)), 0) == Vector(Point(1, 2)))
  }

  test("stats over finite values only") {
    assert(Series.stats(Vector(Point(0, 1), Point(1, 3), Point(2, Double.NaN))) == Some(SeriesStats(1, 3, 2)))
    assert(Series.stats(Vector.empty) == None)
  }

class PlotTest extends UniTest:
  test("x maps time across the width and clamps outside the window") {
    val domain = PlotDomain(1000, 2000, 0, 10)
    assert(domain.x(1500, 200) == 100d)
    assert(domain.x(500, 200) == 0d)
    assert(domain.x(5000, 200) == 200d)
    assert(PlotDomain(1000, 1000, 0, 1).x(1000, 200) == 0d)
  }

  test("y puts higher values nearer the top, a flat range in the middle") {
    val domain = PlotDomain(0, 1, 10, 20)
    assert(domain.y(20, 100) == 0d)
    assert(domain.y(10, 100) == 100d)
    assert(domain.y(15, 100) == 50d)
    assert(domain.y(99, 100) == 0d)
    assert(PlotDomain(0, 1, 5, 5).y(5, 100) == 50d)
    assert(domain.y(Double.NaN, 100) == 50d)
  }

  test("domain pads a small range up to minSpan around its middle") {
    val points = Vector(Point(0, 19), Point(1, 19.5))
    val domain = Plot.domain(points, 0, 1, 2)
    assert(domain.low == 18.25 && domain.high == 20.25)
    val wide = Plot.domain(Vector(Point(0, 10), Point(1, 30)), 0, 1, 2)
    assert(wide.low == 10 && wide.high == 30)
    assert(Plot.domain(Vector.empty, 0, 1, 2) == PlotDomain(0, 1, 0, 1))
  }

  test("windowDomain ends now, or at the newest sample when it is ahead of the phone") {
    assert(Plot.windowDomain(Vector(Point(500, 1)), 1000, 100, 1).startMillis == 900)
    val ahead = Plot.windowDomain(Vector(Point(1500, 1)), 1000, 100, 1)
    assert(ahead.endMillis == 1500 && ahead.startMillis == 1400)
  }

  test("runs split where samples are missing for longer than the gap") {
    val minute = 60000L
    val domain = PlotDomain(0, 3600000L, 0, 1)
    val points = Vector(Point(0, 1), Point(minute, 1), Point(30 * minute, 1), Point(31 * minute, 1), Point(59 * minute, 1))
    val split = Plot.runs(points, domain)
    assert(split.map(_.length) == Vector(2, 2, 1))
    assert(Plot.runs(Vector.empty, domain) == Vector.empty)
  }

  test("a long window widens the gap so downsampled slices stay joined") {
    val week = Window.Week.spanMillis
    val domain = PlotDomain(0, week, 0, 1)
    val hourApart = (0 until 10).toVector.map(i => Point(i.toLong * 3600000L, 1))
    assert(Plot.runs(hourApart, domain).length == 1)
  }

  test("nearest picks the point closest to x") {
    val domain = PlotDomain(0, 100, 0, 1)
    val points = Vector(Point(10, 1), Point(50, 2), Point(90, 3))
    assert(Plot.nearest(points, domain, 60, 100) == Some(Point(50, 2)))
    assert(Plot.nearest(points, domain, Double.NaN, 100) == None)
    assert(Plot.nearest(Vector.empty, domain, 5, 100) == None)
  }
