package com.worxbend.chillmate.platform.panel

import PanelTestSupport.Now
import PanelTestSupport.room
import scala.scalajs.js
import utest.*

object DashLogicTest extends TestSuite:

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
    test("wire rows drop non-finite sample values") {
      val row = SensorRow(
        "hubs/home/sensors/hall",
        "hall",
        "mac",
        Seq(
          SampleRow("s1", "mijia_temperature_celsius", 21.5, "2026-12-04T12:00:00Z", "c"),
          SampleRow("s2", "mijia_humidity_percent", Double.NaN, "2026-12-04T12:00:00Z", "c"),
          SampleRow("s3", "mijia_battery_percent", Double.PositiveInfinity, "2026-12-04T12:00:00Z", "c"),
          SampleRow("s4", "mijia_rssi_dbm", Double.NegativeInfinity, "2026-12-04T12:00:00Z", "c"),
        ),
      )
      assert(Room.fromWire("hubs/home", row).readings.map(_.gauge) == Vector(Gauge.Temperature))
    }
    test("silentSeconds uses the Age reading timestamp rather than a newer sibling gauge") {
      val mixed = Room(
        RoomId("hubs/home/sensors/hall"),
        "hubs/home",
        "hall",
        "mac",
        Vector(
          Reading(Gauge.Age, 30d, Now),
          Reading(Gauge.Temperature, 21d, Now + 50000d),
        ),
      )
      assert(mixed.silentSeconds(Now + 60000d) == Some(90d))
    }
    test("non-finite freshness is Unknown and non-finite gauge scale fraction is 0") {
      val nonFinite = Vector(Some(Double.NaN), Some(Double.PositiveInfinity), Some(Double.NegativeInfinity))
      assert(nonFinite.map(Freshness.of) == Vector(Freshness.Unknown, Freshness.Unknown, Freshness.Unknown))
      assert(Freshness.text(Some(Double.NaN)) == "No readings yet")
      val scale = GaugeScale(0, 100, 0, 1)
      assert(scale.fraction(Double.NaN) == 0d)
      assert(scale.fraction(Double.PositiveInfinity) == 0d)
      assert(scale.fraction(Double.NegativeInfinity) == 0d)
    }
    test("downsampling clamps out-of-range timestamps into valid buckets and stats handles empty") {
      val unsorted = Vector(Point(10, 2), Point(0, 4), Point(20, 6), Point(15, 8))
      val sampled = Series.downsample(unsorted, 2)
      assert(sampled.length == 2)
      assert(sampled.forall(p => p.atMillis.isFinite && p.value.isFinite))
      assert(Series.stats(Vector.empty).isEmpty)
      assert(Series.stats(Vector(Point(1, 5))) == Some(SeriesStats(5d, 5d, 5d)))
      assert(Series.stats(Vector(Point(1, 2), Point(2, 8), Point(3, 5))) == Some(SeriesStats(2d, 8d, 5d)))
    }
    test("home summary computes averages, tie-breaking, humidity, and live counts in one pass") {
      val rooms = Vector(
        Room(
          RoomId("hubs/home/sensors/a"),
          "hubs/home",
          "a",
          "m1",
          Vector(Reading(Gauge.Temperature, 22d, Now), Reading(Gauge.Humidity, 40d, Now), Reading(Gauge.Age, 10d, Now)),
        ),
        Room(
          RoomId("hubs/home/sensors/b"),
          "hubs/home",
          "b",
          "m2",
          Vector(Reading(Gauge.Temperature, 22d, Now), Reading(Gauge.Humidity, 60d, Now), Reading(Gauge.Age, 500d, Now)),
        ),
        Room(
          RoomId("hubs/home/sensors/c"),
          "hubs/home",
          "c",
          "m3",
          Vector(Reading(Gauge.Temperature, 99d, Now), Reading(Gauge.Humidity, 99d, Now), Reading(Gauge.Age, 5000d, Now)),
        ),
      )
      val summary = HomeSummary.of(rooms, Now)
      assert(summary.meanTemperature == Some(22d))
      assert(summary.meanHumidity == Some(50d))
      assert(summary.warmest.map(_.room.title) == Some("a"))
      assert(summary.coolest.map(_.room.title) == Some("a"))
      assert((summary.live, summary.total) == (1, 3))
    }
    test("Plot.paths matches line and area and extracts isolated single-point runs") {
      val domain = PlotDomain(0, 3600000, 0, 10)
      val points = Vector(Point(0, 0), Point(60000, 0), Point(3600000, 10))
      val computed = Plot.paths(points, domain, 60, 10)
      assert(computed.line == Plot.line(points, domain, 60, 10))
      assert(computed.area == Plot.area(points, domain, 60, 10))
      assert(computed.singles == Vector(Point(3600000, 10)))
    }
    test("PlotDomain clamps out-of-range coordinates and Chart.domainFor absorbs future skew") {
      val domain = PlotDomain(100, 200, 10, 20)
      assert(domain.x(50, 600) == 0d)
      assert(domain.x(250, 600) == 600d)
      assert(domain.y(5, 220) == 220d)
      assert(domain.y(25, 220) == 0d)
      assert(domain.x(Double.NaN, 600) == 0d)
      assert(domain.y(Double.NaN, 220) == 110d)

      val skewedPoint = Point(Now + 120000d, 21d)
      val chartData = ChartData(Vector(skewedPoint), Gauge.Temperature, Window.Hour, Now)
      val skewedDomain = Chart.domainFor(chartData.points, chartData)
      assert(skewedDomain.endMillis == Now + 120000d)
      assert(skewedDomain.startMillis == Now + 120000d - Window.Hour.spanMillis)
      assert(skewedDomain.x(skewedPoint.atMillis, 600) == 600d)
    }
    test("DisplayText handles empty room names, short weekdays, and invalid dates without throwing") {
      assert(DisplayText.roomName("") == "")
      assert(DisplayText.roomName("   ") == "   ")
      val validDate = new js.Date(2026, 11, 4, 9, 5, 0, 0) // Friday 4 December 2026 09:05
      assert(DisplayText.day(validDate) == "Friday 4 December")
      assert(DisplayText.shortWeekday(validDate) == "Fri")
      assert(Chart.moment(validDate.getTime(), Window.Week) == "Fri 09:05")
      assert(Chart.moment(validDate.getTime(), Window.Day) == "09:05")
      val invalidDate = new js.Date(Double.NaN)
      assert(DisplayText.clock(invalidDate) == "")
      assert(DisplayText.shortWeekday(invalidDate) == "")
      assert(DisplayText.day(invalidDate) == "")
      assert(DisplayText.moment(validDate.getTime(), Window.Week) == "Fri 09:05")
      assert(DisplayText.moment(Double.NaN, Window.Week) == "")
      assert(DisplayText.moment(Double.NaN, Window.Day) == "")
    }
    test("PageText.httpSuffix formats optional status codes") {
      assert(PageText.httpSuffix(LoadFailure(Some(503))) == ", HTTP 503")
      assert(PageText.httpSuffix(LoadFailure(None)) == "")
    }
    test("PageText.status covers all five status branches with literal messages") {
      val loadingInitial = FeedState(Vector.empty, Map.empty, LoadStatus.Loading, None, Now)
      assert(PageText.status(loadingInitial) == "Loading the rooms.")

      val failedInitialHttp = FeedState(Vector.empty, Map.empty, LoadStatus.Failed(LoadFailure(Some(502))), None, Now)
      assert(
        PageText.status(failedInitialHttp) ==
          "The rooms did not load, HTTP 502. Check that the API is running. The page retries every minute."
      )

      val failedInitialNetwork = FeedState(Vector.empty, Map.empty, LoadStatus.Failed(LoadFailure(None)), None, Now)
      assert(
        PageText.status(failedInitialNetwork) ==
          "The rooms did not load. Check that the API is running. The page retries every minute."
      )

      val loadedAt = new js.Date(2026, 11, 4, 9, 5, 0, 0).getTime()
      val failedRefreshHttp =
        FeedState(Vector(room("hall", 20d, 0d)), Map.empty, LoadStatus.Failed(LoadFailure(Some(503))), Some(loadedAt), Now)
      assert(PageText.status(failedRefreshHttp) == "The last refresh failed, HTTP 503. Showing readings from 09:05.")

      val failedRefreshNetwork =
        FeedState(Vector(room("hall", 20d, 0d)), Map.empty, LoadStatus.Failed(LoadFailure(None)), Some(loadedAt), Now)
      assert(PageText.status(failedRefreshNetwork) == "The last refresh failed. Showing readings from 09:05.")

      val emptyReady = FeedState(Vector.empty, Map.empty, LoadStatus.Ready, Some(Now), Now)
      assert(
        PageText.status(emptyReady) ==
          "No sensors yet. Register a hub, and its sensors appear here after the next scrape."
      )

      val loadedReady = FeedState(Vector(room("hall", 20d, 0d)), Map.empty, LoadStatus.Ready, Some(Now), Now)
      assert(PageText.status(loadedReady) == "")
    }
    test("Plot, PlotDomain, and Arc handle empty series, zero-span, clamping, and the 180-degree boundary") {
      assert(Plot.domain(Vector.empty, 100d, 200d, 2d) == PlotDomain(100d, 200d, 0d, 1d))
      val wideDomain = Plot.domain(Vector(Point(0d, 10d), Point(1d, 20d)), 0d, 1d, 2d)
      assert((wideDomain.low, wideDomain.high) == (10d, 20d))

      val emptyPaths = Plot.paths(Vector.empty, wideDomain, 100d, 50d)
      assert(emptyPaths == PlotPaths("", "", Vector.empty))
      assert(Plot.line(Vector.empty, wideDomain, 100d, 50d) == "")
      assert(Plot.area(Vector.empty, wideDomain, 100d, 50d) == "")
      assert(Plot.runs(Vector.empty, wideDomain).isEmpty)
      assert(Plot.nearest(Vector.empty, wideDomain, 50d, 100d).isEmpty)

      assert(PlotDomain(100d, 100d, 10d, 20d).x(100d, 600d) == 0d)
      assert(PlotDomain(100d, 200d, 10d, 20d).x(150d, 0d) == 0d)
      assert(PlotDomain(100d, 200d, 10d, 20d).x(150d, -10d) == 0d)
      assert(PlotDomain(100d, 200d, 10d, 10d).y(10d, 220d) == 110d)
      assert(PlotDomain(100d, 200d, 10d, 20d).y(15d, 0d) == 0d)
      assert(PlotDomain(100d, 200d, 10d, 20d).y(15d, -10d) == 0d)
      assert(PlotDomain(100d, 200d, 10d, 20d).x(Double.PositiveInfinity, 600d) == 0d)
      assert(PlotDomain(100d, 200d, 10d, 20d).y(Double.NegativeInfinity, 220d) == 110d)

      assert(Plot.clamp(-5d, 0d, 10d) == 0d)
      assert(Plot.clamp(5d, 0d, 10d) == 5d)
      assert(Plot.clamp(15d, 0d, 10d) == 10d)
      assert(Plot.clamp(Double.NaN, 2d, 10d) == 2d)
      assert(Plot.clamp(Double.PositiveInfinity, 2d, 10d) == 2d)

      assert(Arc.path(50d, 40d, -0.5) == Arc.path(50d, 40d, 0d))
      assert(Arc.path(50d, 40d, 1.5) == Arc.path(50d, 40d, 1d))
      assert(Arc.path(50d, 40d, Double.NaN) == Arc.path(50d, 40d, 0d))
      // Sweep is 270 deg: at exact 180 deg (2/3) largeArc is 0; strictly above 180 deg largeArc is 1.
      assert(Arc.path(50d, 40d, 2d / 3d).contains(" 0 0 1 "))
      assert(Arc.path(50d, 40d, 0.67).contains(" 0 1 1 "))
    }
    test("Series drops NaN/Infinity values and downsample handles zero-span and non-positive buckets") {
      val rows = Vector(
        SampleRow("a", "m", 20d, "2026-12-04T12:00:00Z", "c"),
        SampleRow("b", "m", Double.NaN, "2026-12-04T12:01:00Z", "c"),
        SampleRow("c", "m", Double.PositiveInfinity, "2026-12-04T12:02:00Z", "c"),
        SampleRow("d", "m", Double.NegativeInfinity, "2026-12-04T12:03:00Z", "c"),
        SampleRow("e", "m", 22d, "2026-12-04T12:04:00Z", "c"),
      )
      assert(Series.of(rows).map(_.value) == Vector(20d, 22d))

      val identicalTimes = Vector(Point(100d, 2d), Point(100d, 4d), Point(100d, 6d))
      assert(Series.downsample(identicalTimes, 2) == Vector(Point(100d, 4d)))
      assert(Series.downsample(identicalTimes, 0) == identicalTimes)
      assert(Series.downsample(identicalTimes, -3) == identicalTimes)
    }
    test("Room.silentSeconds clamps negative elapsed time under clock skew") {
      val r = room("hall", 21d, 30d)
      assert(r.silentSeconds(Now - 60000d) == Some(30d))
      assert(r.freshness(Now - 60000d) == Freshness.Live)
    }
    test("HomeSummary includes Freshness.Late humidity and temperature while excluding Silent rooms") {
      val lateOnly = Vector(
        Room(
          RoomId("hubs/home/sensors/loft"),
          "hubs/home",
          "loft",
          "m1",
          Vector(Reading(Gauge.Temperature, 19.5, Now), Reading(Gauge.Humidity, 55d, Now), Reading(Gauge.Age, 600d, Now)),
        )
      )
      val lateSummary = HomeSummary.of(lateOnly, Now)
      assert(lateSummary.meanTemperature == Some(19.5))
      assert(lateSummary.meanHumidity == Some(55d))
      assert(lateSummary.warmest.map(_.room.title) == Some("loft"))
      assert(lateSummary.coolest.map(_.room.title) == Some("loft"))
      assert((lateSummary.live, lateSummary.total) == (0, 1))

      val silentOnly = Vector(room("cellar", 15d, 2400d))
      assert(HomeSummary.of(silentOnly, Now) == HomeSummary(None, None, None, None, 0, 1))
      assert(HomeSummary.of(Vector.empty, Now) == HomeSummary(None, None, None, None, 0, 0))

      assert(Freshness.text(Some(60d)) == "Live")
      assert(Freshness.text(Some(600d)) == "10 min ago")
      assert(Freshness.text(Some(3600d)) == "No signal, 1 h ago")
      assert(Freshness.text(None) == "No readings yet")
    }
    test("DisplayText.roomName handles underscores, mixed separators, and blank or separator-only names") {
      assert(DisplayText.roomName("living_room") == "Living room")
      assert(DisplayText.roomName("master_bed-room") == "Master bed room")
      assert(DisplayText.roomName("  guest_room  ") == "Guest room")
      assert(DisplayText.roomName("---") == "---")
      assert(DisplayText.roomName("___") == "___")
    }
    test("Plot.runs guards non-finite domain spans and Plot.windowDomain handles future skew") {
      val points = Vector(Point(0d, 20d), Point(300000d, 21d), Point(1200000d, 22d))
      assert(Plot.runs(points, PlotDomain(Double.NaN, Double.NaN, 0d, 10d)).length == 2)
      assert(Plot.runs(points, PlotDomain(0d, Double.PositiveInfinity, 0d, 10d)).length == 2)

      val skewed = Vector(Point(Now - 60000d, 20d), Point(Now + 180000d, 22d), Point(Double.NaN, 21d))
      val win = Plot.windowDomain(skewed, Now, Window.Day.spanMillis, Gauge.Temperature.scale.minSpan)
      assert(win.endMillis == Now + 180000d)
      assert(win.startMillis == Now + 180000d - Window.Day.spanMillis)
    }
    test("Series.downsample preserves exact epoch-ms averages across >5,004 points in one bucket") {
      val count = 10_000
      val dense = (0 until count).iterator.map { i =>
        Point(Now + i.toDouble, if i % 2 == 0 then 20d else 21d)
      }.toVector :+ Point(Now + 3_600_000d, 25d)
      val sampled = Series.downsample(dense, 2)
      assert(sampled == Vector(Point(Now + 4999.5, 20.5), Point(Now + 3_600_000d, 25d)))
    }
    test("Series.stats skips non-finite values and returns None when none remain") {
      val mixed = Vector(
        Point(1d, Double.NaN),
        Point(2d, 18d),
        Point(3d, Double.PositiveInfinity),
        Point(4d, 22d),
        Point(5d, Double.NegativeInfinity),
      )
      assert(Series.stats(mixed) == Some(SeriesStats(18d, 22d, 20d)))

      val nonFiniteOnly = Vector(
        Point(1d, Double.NaN),
        Point(2d, Double.PositiveInfinity),
        Point(3d, Double.NegativeInfinity),
      )
      assert(Series.stats(nonFiniteOnly).isEmpty)
    }
    test("PlotDomain.x/y guard non-finite dimensions and Plot.nearest returns None for non-finite x") {
      val domain = PlotDomain(100d, 200d, 10d, 20d)
      val zeroSpanDomain = PlotDomain(100d, 100d, 10d, 10d)
      Vector(Double.NaN, Double.PositiveInfinity, Double.NegativeInfinity).foreach { badDim =>
        assert(domain.x(150d, badDim) == 0d)
        assert(domain.y(15d, badDim) == 0d)
        assert(zeroSpanDomain.y(10d, badDim) == 0d)
        assert(domain.y(Double.NaN, badDim) == 0d)
      }

      val points = Vector(Point(100d, 10d), Point(150d, 15d), Point(200d, 20d))
      assert(Plot.nearest(points, domain, Double.NaN, 600d).isEmpty)
      assert(Plot.nearest(points, domain, Double.PositiveInfinity, 600d).isEmpty)
      assert(Plot.nearest(points, domain, Double.NegativeInfinity, 600d).isEmpty)
    }
    test("Gauge.of and Window.All/parse resolve cached enum lookups in order") {
      assert(Gauge.of("mijia_temperature_celsius") == Some(Gauge.Temperature))
      assert(Gauge.of("mijia_reading_age_seconds") == Some(Gauge.Age))
      assert(Gauge.of("unknown_metric").isEmpty)
      assert(Window.All == Vector(Window.Hour, Window.Day, Window.Week))
      assert(Window.All.map(w => Window.parse(Some(w.wire))) == Window.All)
      assert(Window.parse(Some("invalid")) == Window.Day)
      assert(Window.parse(None) == Window.Day)
    }
    test("Series.downsample drops non-finite points in leading, interior, trailing, short, and all-non-finite inputs") {
      val withDirtyEdges = Vector(
        Point(Double.NaN, 10d),
        Point(0d, Double.PositiveInfinity),
        Point(0d, 1d),
        Point(1d, 3d),
        Point(Double.NegativeInfinity, 4d),
        Point(5d, Double.NaN),
        Point(10d, 5d),
        Point(11d, 7d),
        Point(Double.PositiveInfinity, 9d),
        Point(12d, Double.NegativeInfinity),
      )
      assert(Series.downsample(withDirtyEdges, 2) == Vector(Point(0.5, 2d), Point(10.5, 6d)))

      val shortMixed = Vector(Point(Double.NaN, 1d), Point(5d, 20d), Point(6d, Double.PositiveInfinity))
      assert(Series.downsample(shortMixed, 10) == Vector(Point(5d, 20d)))
      assert(Series.downsample(shortMixed, 0) == Vector(Point(5d, 20d)))

      val allNonFinite = Vector(
        Point(Double.NaN, 1d),
        Point(1d, Double.NaN),
        Point(Double.PositiveInfinity, 2d),
        Point(2d, Double.NegativeInfinity),
      )
      assert(Series.downsample(allNonFinite, 10) == Vector.empty)
      assert(Series.downsample(allNonFinite, 2) == Vector.empty)
      assert(Series.downsample(allNonFinite, 0) == Vector.empty)

      val reversedExtremeSpan = Vector(
        Point(Double.MaxValue, 10d),
        Point(Double.MaxValue, 20d),
        Point(-Double.MaxValue, 30d),
      )
      val sampledExtreme = Series.downsample(reversedExtremeSpan, 2)
      assert(sampledExtreme.nonEmpty)
      assert(sampledExtreme.forall(_.value.isFinite))
    }
    test("Room.value and HomeSummary ignore non-finite readings") {
      val onlyNonFinite = Room(
        RoomId("hubs/home/sensors/bad"),
        "hubs/home",
        "bad",
        "m1",
        Vector(
          Reading(Gauge.Temperature, Double.NaN, Now),
          Reading(Gauge.Humidity, Double.PositiveInfinity, Now),
          Reading(Gauge.Battery, Double.NegativeInfinity, Now),
          Reading(Gauge.Age, 5d, Now),
        ),
      )
      assert(onlyNonFinite.value(Gauge.Temperature).isEmpty)
      assert(onlyNonFinite.value(Gauge.Humidity).isEmpty)
      assert(onlyNonFinite.value(Gauge.Battery).isEmpty)

      val fallbackToFinite = Room(
        RoomId("hubs/home/sensors/mixed"),
        "hubs/home",
        "mixed",
        "m2",
        Vector(
          Reading(Gauge.Temperature, Double.NaN, Now),
          Reading(Gauge.Temperature, 22d, Now),
          Reading(Gauge.Humidity, Double.NegativeInfinity, Now),
          Reading(Gauge.Humidity, 45d, Now),
          Reading(Gauge.Age, 5d, Now),
        ),
      )
      assert(fallbackToFinite.value(Gauge.Temperature) == Some(22d))
      assert(fallbackToFinite.value(Gauge.Humidity) == Some(45d))

      val mixedSummary = HomeSummary.of(Vector(onlyNonFinite, fallbackToFinite), Now)
      assert(mixedSummary.meanTemperature == Some(22d))
      assert(mixedSummary.meanHumidity == Some(45d))
      assert(mixedSummary.warmest.map(_.room.title) == Some("mixed"))
      assert(mixedSummary.coolest.map(_.room.title) == Some("mixed"))
      assert((mixedSummary.live, mixedSummary.total) == (2, 2))

      val nonFiniteOnlySummary = HomeSummary.of(Vector(onlyNonFinite), Now)
      assert(nonFiniteOnlySummary == HomeSummary(None, None, None, None, 1, 1))
    }
  }
