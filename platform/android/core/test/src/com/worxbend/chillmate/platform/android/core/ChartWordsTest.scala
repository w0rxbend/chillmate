package com.worxbend.chillmate.platform.android.core

import java.time.ZoneId
import wvlet.uni.test.UniTest

class ChartWordsTest extends UniTest:
  private val utc: ZoneId = ZoneId.of("UTC")
  private val now: Long = Instants.millis("2026-12-18T03:11:00Z").get
  private val minute: Long = 60000L

  private def at(address: String): BaseUrl = BaseUrl.parse(address).toOption.get

  test("an address with no port says so and names the compose default, not this app's 5175") {
    val bare = at("foo")
    assert(bare.port == None)
    val message = StatusText.failure(LoadFailure.Unreachable, bare)
    assert(message.title == "Cannot reach the server")
    assert(message.detail.contains("The address has no port"))
    assert(message.detail.contains("CHILLMATE_PANEL_PORT"))
    assert(message.detail.contains("http://foo:5173"))
    assert(!message.detail.contains("5175"))
    assert(StatusText.failure(LoadFailure.TimedOut, bare).detail.contains("has no port"))
    assert(StatusText.check(at("http://127.0.0.1")).contains("has no port"))
  }

  test("a loopback address points at adb reverse for the port typed, not at 10.0.2.2") {
    val loop = at("http://127.0.0.1:5175")
    assert(loop.port == Some(5175))
    val detail = StatusText.failure(LoadFailure.Unreachable, loop).detail
    assert(detail.contains("adb reverse tcp:5175 tcp:5175"))
    assert(detail.contains("127.0.0.1 is this phone itself"))
    assert(!detail.contains("10.0.2.2"))
    assert(StatusText.check(at("localhost:8080")).contains("adb reverse tcp:8080 tcp:8080"))
    val compose = StatusText.check(at("http://127.0.0.1:5173"))
    assert(compose.contains("adb reverse tcp:5173 tcp:5173"))
    assert(!compose.contains("5175"))
    assert(StatusText.failure(LoadFailure.TimedOut, loop).detail.contains("adb reverse"))
  }

  test("a LAN or emulator address with a port gets the stack, adb reverse and Wi-Fi advice for that port") {
    val lan = at("http://192.168.1.20:5175")
    assert(StatusText.check(lan) == StatusText.where(5175))
    assert(StatusText.check(BaseUrl.Default) == StatusText.where(5175))
    assert(StatusText.failure(LoadFailure.Unreachable, lan).detail ==
      s"Nothing answered at http://192.168.1.20:5175. ${StatusText.where(5175)}")
    val where = StatusText.where(5173)
    assert(where.contains("adb reverse tcp:5173 tcp:5173") && where.contains("http://127.0.0.1:5173"))
    assert(where.contains("numeric LAN IP") && where.contains("port 5173"))
    assert(!where.contains("5175"))
  }

  // BadAddress is left out: its address is an example of the format, not advice about the port.
  test("no advice for a dashboard on the compose port 5173 points at 5175") {
    val compose = at("http://10.0.2.2:5173")
    val all = Vector(
      LoadFailure.Offline,
      LoadFailure.NeedsLocalNetwork,
      LoadFailure.Unreachable,
      LoadFailure.TimedOut,
      LoadFailure.HostRejected,
      LoadFailure.NameRejected,
      LoadFailure.Http(404, None),
      LoadFailure.Http(502, None),
      LoadFailure.BadDocument,
      LoadFailure.TooLarge,
    )
    all.foreach { failure =>
      val message = StatusText.failure(failure, compose)
      assert(!message.title.contains("5175") && !message.detail.contains("5175"))
    }
    assert(StatusText.failure(LoadFailure.BadDocument, compose).detail.contains("5173 if it is not set"))
  }

  test("the API's Host refusal mirrors the typed port in its adb reverse advice") {
    val message = StatusText.failure(LoadFailure.HostRejected, at("http://10.0.2.2:5173"))
    assert(message.title == "The API refused this address")
    assert(message.detail.contains("adb reverse tcp:5173 tcp:5173"))
    assert(message.detail.contains("http://127.0.0.1:5173"))
    assert(message.detail.contains("CHILLMATE_PANEL_PORT"))
    assert(!message.detail.contains("changeOrigin"))
  }

  test("Vite's refusal of a host name asks for the numeric LAN IP") {
    val message = StatusText.failure(LoadFailure.NameRejected, at("http://mypc.local:5175"))
    assert(message.title == "The dashboard refused this name")
    assert(message.detail.contains("not to \"mypc.local\"."))
    assert(message.detail.contains("numeric LAN IP") && message.detail.contains("http://192.168.1.20:5175"))
    assert(StatusText.short(LoadFailure.NameRejected) == "the dashboard refused this name")
    // A loopback name Vite does not know, such as localhost with a final dot, gets 127.0.0.1 instead.
    val dotted = StatusText.failure(LoadFailure.NameRejected, at("http://localhost.:5173")).detail
    assert(dotted.contains("Use http://127.0.0.1:5173."))
    assert(!dotted.contains("LAN IP"))
  }

  test("table rows are newest first, with the window's time words and the unit") {
    val points = Vector(Point(now - 2 * minute, 19.04), Point(now - minute, 19.46), Point(now, 19.9))
    val rows = ChartTable.rows(points, Gauge.Temperature, Window.Day, utc)
    assert(rows == Vector(
      TableRow("03:11", "19.9\u00A0°C"),
      TableRow("03:10", "19.5\u00A0°C"),
      TableRow("03:09", "19.0\u00A0°C"),
    ))
    assert(rows.head.spoken == "03:11, 19.9\u00A0°C")
    val week = ChartTable.rows(points.take(1), Gauge.Humidity, Window.Week, utc)
    assert(week == Vector(TableRow("Fri 03:09", "19%")))
    assert(ChartTable.rows(Vector.empty, Gauge.Battery, Window.Hour, utc).isEmpty)
  }

  test("a long history is averaged into at most 48 rows, and the caption says so") {
    val points = Vector.tabulate(1440)(i => Point(now - (1439 - i) * minute, i.toDouble))
    val rows = ChartTable.rows(points, Gauge.Humidity, Window.Day, utc)
    assert(rows.length == ChartTable.MaxRows)
    // The newest of 48 slices over 1439 minutes holds minutes 1410 to 1439; their mean time is 02:56:30.
    assert(rows.head.time == "02:56")
    assert(rows.head.value.dropRight(1).toDouble > rows.last.value.dropRight(1).toDouble)
    assert(ChartTable.caption(Gauge.Humidity, 1440, 48) == "Humidity, newest first: 1440 samples averaged into 48 rows")
    assert(ChartTable.caption(Gauge.Temperature, 3, 3) == "Temperature, newest first: 3 samples")
    assert(ChartTable.caption(Gauge.Temperature, 1, 1) == "Temperature, newest first: 1 sample")
  }

  test("the axis start is an age, not a clock that equals now") {
    val domain = PlotDomain(now - Window.Day.spanMillis, now, 18d, 20d)
    val labels = ChartAxis.times(domain, Window.Day, utc)
    assert(labels.map(_.text) == Vector("24 h ago", "15:11", "now"))
    assert(labels.map(_.fraction) == Vector(0d, 0.5d, 1d))
    val week = PlotDomain(now - Window.Week.spanMillis, now, 18d, 20d)
    assert(ChartAxis.times(week, Window.Week, utc).map(_.text) == Vector("7 d ago", "Mon 15:11", "now"))
    val hour = PlotDomain(now - Window.Hour.spanMillis, now, 18d, 20d)
    assert(ChartAxis.times(hour, Window.Hour, utc).map(_.text) == Vector("1 h ago", "02:41", "now"))
  }

  test("axis labels sit at the edges and the middle, and a middle label that would touch is left out") {
    val labels = Vector(AxisLabel(0d, "24 h ago"), AxisLabel(0.5d, "15:11"), AxisLabel(1d, "now"))
    val tenPerChar: String => Double = _.length * 10d
    val wide = ChartAxis.place(labels, 300d, tenPerChar, 8d)
    assert(wide == Vector(labels(0) -> 0d, labels(1) -> 125d, labels(2) -> 270d))
    // 24 h ago ends at 80; 15:11 would start at 75.
    val narrow = ChartAxis.place(labels, 200d, tenPerChar, 8d)
    assert(narrow == Vector(labels(0) -> 0d, labels(2) -> 170d))
    // Just enough room on both sides.
    assert(ChartAxis.place(labels, 226d, tenPerChar, 8d).length == 3)
    assert(ChartAxis.place(labels, 225d, tenPerChar, 8d).length == 2)
    assert(ChartAxis.place(labels.take(1), 100d, tenPerChar, 8d) == Vector(labels(0) -> 0d))
  }
