package com.worxbend.chillmate.platform.android.core

import wvlet.uni.test.UniTest

class PagingTest extends UniTest:
  /** Serves pages from a map keyed by token, recording the tokens asked for. */
  private final class Pages(pages: Map[Option[String], Either[LoadFailure, Page[Int]]]):
    val asked = Vector.newBuilder[Option[String]]

    def fetch(token: Option[String]): Either[LoadFailure, Page[Int]] =
      asked += token
      pages.getOrElse(token, Left(LoadFailure.BadDocument))

  test("follows every page until the token is absent") {
    val pages = Pages(
      Map(
        None -> Right(Page(Vector(1, 2), Some("a"))),
        Some("a") -> Right(Page(Vector(3), Some("b"))),
        Some("b") -> Right(Page(Vector(4), None)),
      )
    )
    assert(Paging.all(pages.fetch) == Right(Vector(1, 2, 3, 4)))
    assert(pages.asked.result() == Vector(None, Some("a"), Some("b")))
  }

  test("stops on an empty page, a repeated token, or an empty token") {
    val empty = Pages(Map(None -> Right(Page(Vector.empty, Some("a")))))
    assert(Paging.all(empty.fetch) == Right(Vector.empty))
    assert(empty.asked.result() == Vector(None))

    val repeat = Pages(Map(None -> Right(Page(Vector(1), Some("a"))), Some("a") -> Right(Page(Vector(2), Some("a")))))
    assert(Paging.all(repeat.fetch) == Right(Vector(1, 2)))

    val blank = Pages(Map(None -> Right(Page(Vector(1), Some("")))))
    assert(Paging.all(blank.fetch) == Right(Vector(1)))
  }

  test("stops at the row and page limits") {
    val endless: Option[String] => Either[LoadFailure, Page[Int]] =
      token => Right(Page(Vector(1, 1), Some(token.fold("0")(t => (t.toInt + 1).toString))))
    assert(Paging.all(endless, maxRows = 5).map(_.length) == Right(6))
    assert(Paging.all(endless, maxPages = 3).map(_.length) == Right(6))
  }

  test("collect says whether the list ended or a limit stopped it, and counts the pages") {
    val endless: Option[String] => Either[LoadFailure, Page[Int]] =
      token => Right(Page(Vector(1, 1), Some(token.fold("0")(t => (t.toInt + 1).toString))))
    assert(Paging.collect(endless, maxRows = 5, maxPages = 200) == Right(Collected(Vector.fill(6)(1), 3, complete = false)))
    assert(Paging.collect(endless, maxRows = 100, maxPages = 2) == Right(Collected(Vector.fill(4)(1), 2, complete = false)))
    val two = Pages(Map(None -> Right(Page(Vector(1), Some("a"))), Some("a") -> Right(Page(Vector(2), None))))
    assert(Paging.collect(two.fetch, maxRows = 2, maxPages = 2) == Right(Collected(Vector(1, 2), 2, complete = true)))
  }

  test("the first failure ends the list") {
    val pages = Pages(Map(None -> Right(Page(Vector(1), Some("a"))), Some("a") -> Left(LoadFailure.TimedOut)))
    assert(Paging.all(pages.fetch) == Left(LoadFailure.TimedOut))
  }

class LoadsTest extends UniTest:
  private val base = BaseUrl.Default

  private def sensor(name: String, display: String): String =
    s"""{"name":"$name","display_name":"$display","mac":"M","latest_samples":[
       |{"metric":"mijia_temperature_celsius","value":20.5,"observed_at":"2026-12-02T15:04:05Z"}]}""".stripMargin

  test("rooms reads every hub and every page of sensors, sorted by hub then sensor") {
    val replies = Map(
      ApiPaths.hubs(base, None) -> """{"hubs":[{"name":"hubs/b"}],"next_page_token":"h2"}""",
      ApiPaths.hubs(base, Some("h2")) -> """{"hubs":[{"name":"hubs/a"}]}""",
      ApiPaths.sensors(base, "hubs/a", None) -> s"""{"sensors":[${sensor("hubs/a/sensors/z", "zed")}],"next_page_token":"s2"}""",
      ApiPaths.sensors(base, "hubs/a", Some("s2")) -> s"""{"sensors":[${sensor("hubs/a/sensors/m", "em")}]}""",
      ApiPaths.sensors(base, "hubs/b", None) -> s"""{"sensors":[${sensor("hubs/b/sensors/a", "ay")}]}""",
    )
    val fetch: Fetch = url => replies.get(url).toRight(LoadFailure.Http(404, None))
    val rooms = Loads.rooms(fetch, base)
    assert(rooms.map(_.map(_.id.value)) == Right(Vector("hubs/a/sensors/m", "hubs/a/sensors/z", "hubs/b/sensors/a")))
    assert(rooms.map(_.head.value(Gauge.Temperature)) == Right(Some(20.5)))
  }

  test("the directory counts every listed hub, including one with no sensors") {
    val replies = Map(
      ApiPaths.hubs(base, None) -> """{"hubs":[{"name":"hubs/a"},{"name":"hubs/empty"}]}""",
      ApiPaths.sensors(base, "hubs/a", None) -> s"""{"sensors":[${sensor("hubs/a/sensors/z", "zed")}]}""",
      ApiPaths.sensors(base, "hubs/empty", None) -> """{"sensors":[]}""",
    )
    val fetch: Fetch = url => replies.get(url).toRight(LoadFailure.Http(404, None))
    val directory = Loads.directory(fetch, base)
    assert(directory.map(_.hubs) == Right(2))
    assert(directory.map(_.rooms.map(_.id.value)) == Right(Vector("hubs/a/sensors/z")))
    assert(directory.map(StatusText.reached) == Right("Reached the API: 2 hubs, 1 sensor."))
  }

  test("a failing hub fails the load, and no hubs is an empty list") {
    val failing: Fetch = url =>
      if url == ApiPaths.hubs(base, None) then Right("""{"hubs":[{"name":"hubs/a"}]}""")
      else Left(LoadFailure.Http(500, Some("boom")))
    assert(Loads.rooms(failing, base) == Left(LoadFailure.Http(500, Some("boom"))))
    val none: Fetch = _ => Right("""{"hubs":[]}""")
    assert(Loads.rooms(none, base) == Right(Vector.empty))
  }

  test("history asks for the window from an hour ago with no end, and keeps only that metric, in time order") {
    val room = Room(RoomId("hubs/home/sensors/x"), "hubs/home", "x", "M", Vector.empty)
    val now = 1796227445000L
    val expected = ApiPaths.samples(base, room.id, Gauge.Humidity, Slice(now - Window.Hour.spanMillis, None), None)
    val fetch: Fetch = url =>
      if url != expected then Left(LoadFailure.Http(400, None))
      else
        Right("""{"samples":[
                |{"metric":"mijia_humidity_percent","value":41,"observed_at":"2026-12-02T16:00:00Z"},
                |{"metric":"mijia_temperature_celsius","value":20,"observed_at":"2026-12-02T15:30:00Z"},
                |{"metric":"mijia_humidity_percent","value":40,"observed_at":"2026-12-02T15:30:00Z"}]}""".stripMargin)
    assert(Loads.history(fetch, base, room.id, Gauge.Humidity, Window.Hour, now).map(_.map(_.value)) == Right(Vector(40d, 41d)))
  }


  test("the history of a sensor the API no longer has fails with the API's 404, not a load that never ends") {
    val fetch: Fetch = url =>
      if url.contains("/v1/hubs/home/sensors/gone/samples?") then Left(LoadFailure.Http(404, Some("The sensor does not exist.")))
      else Left(LoadFailure.BadDocument)
    val outcome = Loads.history(fetch, base, RoomId("hubs/home/sensors/gone"), Gauge.Temperature, Window.Week, 1796227445000L)
    assert(outcome == Left(LoadFailure.Http(404, Some("The sensor does not exist."))))
    val shown = ChartModel.Empty.watchedBy(screen = true).select(ChartKey(RoomId("hubs/home/sensors/gone"), Gauge.Temperature, Window.Week))
    val (loading, id) = shown.begin
    assert(DetailText.note(loading.finish(id, outcome, 1796227445000L).snapshot) == "The history did not load: HTTP 404.")
  }

  private val room = Room(RoomId("hubs/home/sensors/x"), "hubs/home", "x", "M", Vector.empty)
  private val now = 1797465600000L

  /** Sample times every stepMillis over the week before now, the newest one second before now. */
  private def week(stepMillis: Long): Vector[Long] =
    (1L to Window.Week.spanMillis / stepMillis).map(i => now - Window.Week.spanMillis + i * stepMillis - 1000L).toVector

  test("a full week at the stack's 30 s scrape keeps every sample, the newest included") {
    val stamps = week(30000L)
    assert(stamps.length == 20160)
    val server = SamplesServer(stamps, Gauge.Temperature.metric, ApiPaths.PageSize)
    val points = Loads.history(server.fetch, base, room.id, Gauge.Temperature, Window.Week, now).toOption.get
    assert(points.length == stamps.length)
    assert(points.last.atMillis == stamps.last)
    assert(points.head.atMillis == stamps.head)
    assert(points.map(_.atMillis) == stamps)
  }

  test("past the row limit the oldest days go and the newest sample stays, with no hole") {
    val stamps = week(10000L)
    val server = SamplesServer(stamps, Gauge.Temperature.metric, ApiPaths.PageSize)
    val points = Loads.history(server.fetch, base, room.id, Gauge.Temperature, Window.Week, now).toOption.get
    assert(points.last.atMillis == stamps.last)
    assert(points.length == 4 * 8640)
    assert(points.head.atMillis >= now - 4L * Slice.MaxMillis)
    assert(points.map(_.atMillis) == stamps.takeRight(points.length))
    assert(points.length <= Loads.HistoryMaxRows)
  }

  test("the newest day cut short by the limit is still kept, as nothing newer exists") {
    val stamps = week(30000L)
    val server = SamplesServer(stamps, Gauge.Temperature.metric, 100)
    val points = Loads.history(server.fetch, base, room.id, Gauge.Temperature, Window.Week, now, maxRows = 500).toOption.get
    assert(points.length == 500)
    assert(points.head.atMillis >= now - Slice.MaxMillis)
  }

  test("a sample stamped after the phone's clock still arrives, and every page of a slice keeps its bounds") {
    val ahead = now + 120000L
    val server = SamplesServer(Vector(now - 60000L, now, ahead), Gauge.Temperature.metric, 1)
    val points = Loads.history(server.fetch, base, room.id, Gauge.Temperature, Window.Hour, now).toOption.get
    assert(points.map(_.atMillis) == Vector(now - 60000L, now, ahead))
    val queries = server.urls.map(SamplesServer.query)
    assert(queries.length == 3)
    assert(queries.forall(q => !q.contains("interval_end") && q.get("interval_start").contains(Instants.stamp(now - 3600000L))))
  }

  test("a week reads seven slices newest first, each with its own token chain") {
    val stamps = week(600000L)
    val server = SamplesServer(stamps, Gauge.Temperature.metric, 100)
    val points = Loads.history(server.fetch, base, room.id, Gauge.Temperature, Window.Week, now).toOption.get
    assert(points.map(_.atMillis) == stamps)
    val starts = server.urls.map(SamplesServer.query).map(_("interval_start")).distinct
    assert(starts == Slice.newestFirst(Window.Week, now).map(slice => Instants.stamp(slice.startMillis)))
  }

  test("a failure in an older slice fails the whole history") {
    val stamps = week(600000L)
    val server = SamplesServer(stamps, Gauge.Temperature.metric, 1000)
    val failing: Fetch = url =>
      if SamplesServer.query(url).contains("interval_end") then Left(LoadFailure.TimedOut) else server.fetch(url)
    assert(Loads.history(failing, base, room.id, Gauge.Temperature, Window.Week, now) == Left(LoadFailure.TimedOut))
  }

  test("a week that is no longer wanted stops before its next slice, and says it was stopped") {
    val stamps = week(600000L)
    val server = SamplesServer(stamps, Gauge.Temperature.metric, 1000)
    val fetch = Fetch.whileWanted(server.fetch, () => server.urls.isEmpty)
    assert(Loads.history(fetch, base, room.id, Gauge.Temperature, Window.Week, now) == Left(LoadFailure.Cancelled))
    assert(server.urls.length == 1)
    assert(Fetch.whileWanted(server.fetch, () => true)(server.urls.head).isRight)
  }
