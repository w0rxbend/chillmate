package com.worxbend.chillmate.platform.panel

import utest.*

object DashLogicTest extends TestSuite:
  private val Now: Double = 1_800_000_000_000d

  private def room(id: String, temperature: Double, ageSeconds: Double): Room =
    Room(
      RoomId(s"hubs/home/sensors/$id"),
      "hubs/home",
      id,
      "A4:C1:38:00:00:01",
      Vector(Reading(Gauge.Temperature, temperature, Now), Reading(Gauge.Age, ageSeconds, Now)),
    )

  val tests: Tests = Tests {
    test("freshness splits at five and thirty minutes") {
      val shown = Vector(Some(300d), Some(301d), Some(1800d), Some(1801d), None).map(Freshness.of)
      assert(shown == Vector(Freshness.Live, Freshness.Late, Freshness.Late, Freshness.Silent, Freshness.Unknown))
    }
    test("a room is silent for its age plus the time since the scrape") {
      assert(room("hall", 20d, 30d).silentSeconds(Now + 60000d) == Some(90d))
    }
    test("a room without an age reading has unknown freshness") {
      val bare = Room(RoomId("hubs/home/sensors/x"), "hubs/home", "x", "", Vector.empty)
      assert(bare.freshness(Now) == Freshness.Unknown)
    }
    test("the summary leaves silent rooms out of the figures but counts them") {
      val rooms = Vector(room("warm", 24d, 0d), room("cool", 18d, 0d), room("gone", 40d, 5000d))
      val summary = HomeSummary.of(rooms, Now)
      assert(summary.meanTemperature == Some(21d))
      assert(summary.warmest.map(_.room.title) == Some("warm"))
      assert(summary.coolest.map(_.room.title) == Some("cool"))
      assert((summary.live, summary.total) == (2, 3))
    }
    test("the wire row keeps known gauges with a readable time") {
      val row = SensorRow(
        "hubs/home/sensors/hall",
        "hall",
        "mac",
        Seq(
          SampleRow("s1", "mijia_temperature_celsius", 21.5, "2026-12-04T12:00:00Z", "c"),
          SampleRow("s2", "other_metric", 1d, "2026-12-04T12:00:00Z", "c"),
          SampleRow("s3", "mijia_humidity_percent", 40d, "not a time", "c"),
        ),
      )
      assert(Room.fromWire("hubs/home", row).readings.map(_.gauge) == Vector(Gauge.Temperature))
    }
    test("a series drops unreadable times and sorts by time") {
      val rows = Vector(
        SampleRow("b", "m", 2d, "2026-12-04T12:01:00Z", "c"),
        SampleRow("x", "m", 9d, "bad", "c"),
        SampleRow("a", "m", 1d, "2026-12-04T12:00:00Z", "c"),
      )
      assert(Series.of(rows).map(_.value) == Vector(1d, 2d))
    }
    test("downsampling averages into equal slices of time") {
      val points = Vector(Point(0, 1), Point(1, 3), Point(10, 5), Point(11, 7))
      assert(Series.downsample(points, 2) == Vector(Point(0.5, 2), Point(10.5, 6)))
    }
    test("downsampling leaves a short series alone") {
      val points = Vector(Point(0, 1), Point(1, 3))
      assert(Series.downsample(points, 10) == points)
    }
    test("a flat series is padded to the minimum span around its value") {
      val domain = Plot.domain(Vector(Point(0, 20), Point(1, 20)), 0, 1, 2)
      assert((domain.low, domain.high) == (19d, 21d))
    }
    test("a line maps time to x and puts higher values nearer the top") {
      val domain = PlotDomain(0, 10, 0, 10)
      assert(Plot.line(Vector(Point(0, 0), Point(10, 10)), domain, 100, 50) == "M0 50 L100 0")
    }
    test("the area closes the line down to the bottom edge") {
      val domain = PlotDomain(0, 10, 0, 10)
      assert(Plot.area(Vector(Point(0, 0), Point(10, 10)), domain, 100, 50) == "M0 50 L100 0 L100 50 L0 50 Z")
    }
    test("the line breaks where samples are missing") {
      val domain = PlotDomain(0, 3600000, 0, 10)
      val points = Vector(Point(0, 0), Point(60000, 0), Point(3600000, 10))
      assert(Plot.line(points, domain, 60, 10) == "M0 10 L1 10 M60 0")
    }
    test("a gap on a long window is wider than a downsampling slice") {
      val week = 7d * 86400000d
      val points = Vector(Point(0, 0), Point(3600000, 0))
      assert(Plot.runs(points, PlotDomain(0, week, 0, 1)).length == 1)
      assert(Plot.runs(points, PlotDomain(0, 3600000, 0, 1)).length == 2)
    }
    test("the nearest point is the one closest in x") {
      val domain = PlotDomain(0, 10, 0, 1)
      val points = Vector(Point(0, 0), Point(5, 0), Point(10, 0))
      assert(Plot.nearest(points, domain, 70, 100) == Some(Point(5, 0)))
    }
    test("a full ring starts and ends at the same height across the gap") {
      assert(Arc.path(50, 40, 1) == "M21.7 78.3 A40 40 0 1 1 78.3 78.3")
    }
    test("a short ring uses the small arc") {
      assert(Arc.path(50, 40, 0.1).contains(" 0 0 1 "))
    }
    test("a scale clamps values outside its bounds") {
      assert(Vector(-5d, 50d, 500d).map(GaugeScale(0, 100, 0, 1).fraction) == Vector(0d, 0.5, 1d))
    }
    test("room names read as words") {
      assert(DisplayText.roomName("living-room") == "Living room")
    }
    test("rooms past the sixth get the neutral colour, not a repeated one") {
      assert(DisplayText.accent(0) != DisplayText.accent(5))
      assert(DisplayText.accent(6) == DisplayText.accent(7))
    }
    test("the status line is empty when rooms loaded") {
      val feed = FeedState(Vector(room("hall", 20d, 0d)), Map.empty, LoadStatus.Ready, Some(Now), Now)
      assert(PageText.status(feed) == "")
    }
    test("the status line explains a first load that failed") {
      val feed = FeedState(Vector.empty, Map.empty, LoadStatus.Failed(LoadFailure(Some(502))), None, Now)
      assert(PageText.status(feed).startsWith("The rooms did not load, HTTP 502."))
    }
  }
