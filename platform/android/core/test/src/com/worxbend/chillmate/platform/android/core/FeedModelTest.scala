package com.worxbend.chillmate.platform.android.core

import java.time.ZoneId
import wvlet.uni.test.UniTest

class FeedModelTest extends UniTest:
  private val now = 1796223845000L
  private val kitchen = Room(RoomId("hubs/h/sensors/kitchen"), "hubs/h", "kitchen", "M", Vector.empty)
  private val loft = Room(RoomId("hubs/h/sensors/loft"), "hubs/h", "loft", "M", Vector.empty)

  private def started(model: FeedModel): (FeedModel, Long) = model.beginRefresh(now).get

  test("a refresh marks the feed busy and refuses a second one until it ends") {
    val (busy, gen) = started(FeedModel.Initial)
    assert(busy.state.refreshing)
    assert(busy.beginRefresh(now) == None)
    val (done, due) = busy.finishRooms(gen, Right(Vector(kitchen)), now)
    assert(!done.state.refreshing)
    assert(done.state.status == LoadStatus.Ready)
    assert(done.state.loadedAtMillis == Some(now))
    assert(due == Vector(kitchen))
    assert(done.beginRefresh(now).isDefined)
  }

  test("a failed refresh keeps the rows of the last good load") {
    val (busy, gen) = started(FeedModel.Initial)
    val (loaded, _) = busy.finishRooms(gen, Right(Vector(kitchen)), now)
    val (again, gen2) = started(loaded)
    val (failed, due) = again.finishRooms(gen2, Left(LoadFailure.Unreachable), now + 60000L)
    assert(failed.state.rooms == Vector(kitchen))
    assert(failed.state.status == LoadStatus.Failed(LoadFailure.Unreachable))
    assert(failed.state.loadedAtMillis == Some(now))
    assert(due.isEmpty)
  }

  /** One good load of both rooms at atMillis, and the rooms whose trend it asks for. */
  private def loaded(model: FeedModel, atMillis: Long): (FeedModel, Vector[Room]) =
    val (busy, gen) = started(model)
    busy.finishRooms(gen, Right(Vector(kitchen, loft)), atMillis)

  /** kitchen's trend arrives and loft's fails, so only loft is missing one. */
  private def replied(model: FeedModel): FeedModel =
    model.finishTrend(model.generation, kitchen.id, Right(Vector(Point(now, 20))))
      .finishTrend(model.generation, loft.id, Left(LoadFailure.TimedOut))

  test("trends reload for every room once five minutes old, so every fifth minute load, otherwise only where missing") {
    val (first, due1) = loaded(FeedModel.Initial, now)
    assert(due1 == Vector(kitchen, loft))
    val (second, due2) = loaded(replied(first), now + 60000L)
    assert(due2 == Vector(loft))
    val fifth = (2 to 4).foldLeft(second) { (model, minute) =>
      val (next, due) = loaded(replied(model), now + minute * 60000L)
      assert(due == Vector(loft))
      next
    }
    val (sixth, due6) = loaded(replied(fifth), now + FeedModel.TrendMillis)
    assert(due6 == Vector(kitchen, loft))
    assert(loaded(replied(sixth), now + FeedModel.TrendMillis + 60000L)._2 == Vector(loft))
  }

  test("the first load after a long time in the background reloads every trend") {
    val (first, _) = loaded(FeedModel.Initial, now)
    val withTrends = Vector(kitchen, loft).foldLeft(first)((model, room) =>
      model.finishTrend(model.generation, room.id, Right(Vector(Point(now, 20))))
    )
    val (_, soon) = loaded(withTrends, now + 60000L)
    assert(soon.isEmpty)
    val (afterNight, due) = loaded(withTrends, now + 8L * 3600000L)
    assert(due == Vector(kitchen, loft))
    assert(afterNight.trendsAtMillis == Some(now + 8L * 3600000L))
  }

  test("a clock that went back still reloads every trend, and reset forgets when trends loaded") {
    val (first, _) = loaded(FeedModel.Initial, now)
    val withTrends = Vector(kitchen, loft).foldLeft(first)((model, room) =>
      model.finishTrend(model.generation, room.id, Right(Vector(Point(now, 20))))
    )
    assert(loaded(withTrends, now - 3600000L)._2 == Vector(kitchen, loft))
    assert(withTrends.reset.trendsAtMillis == None)
  }

  test("a failed trend keeps the old one, and trends of rooms that left are dropped") {
    val (busy, gen) = started(FeedModel.Initial)
    val (loaded, _) = busy.finishRooms(gen, Right(Vector(kitchen, loft)), now)
    val trend = Vector(Point(now, 20))
    val withTrend = loaded.finishTrend(gen, kitchen.id, Right(trend))
    assert(withTrend.finishTrend(gen, kitchen.id, Left(LoadFailure.TimedOut)).state.trends(kitchen.id) == trend)
    val (busy2, gen2) = started(withTrend)
    val (onlyLoft, _) = busy2.finishRooms(gen2, Right(Vector(loft)), now)
    assert(onlyLoft.state.trends.isEmpty)
    assert(onlyLoft.finishTrend(gen2, kitchen.id, Right(trend)).state.trends.isEmpty)
  }

  test("a trend still loading is not asked for again at the next minute") {
    val (first, due1) = loaded(FeedModel.Initial, now)
    assert(due1 == Vector(kitchen, loft))
    val (second, due2) = loaded(first, now + 60000L)
    assert(due2.isEmpty)
    val withKitchen = second.finishTrend(second.generation, kitchen.id, Right(Vector(Point(now, 20))))
    val (third, due3) = loaded(withKitchen, now + 120000L)
    assert(due3.isEmpty)
    assert(third.pendingTrends == Set(loft.id))
  }

  test("a trend that failed is asked for again at the next minute") {
    val (first, _) = loaded(FeedModel.Initial, now)
    val failed = first.finishTrend(first.generation, loft.id, Left(LoadFailure.TimedOut))
    assert(loaded(failed, now + 60000L)._2 == Vector(loft))
  }

  test("the five-minute reload does not queue a room whose trend is still waiting") {
    val (first, _) = loaded(FeedModel.Initial, now)
    val withKitchen = first.finishTrend(first.generation, kitchen.id, Right(Vector(Point(now, 20))))
    // A slow server: loft's first trend is still queued when every trend falls due again.
    val (later, due) = loaded(withKitchen, now + FeedModel.TrendMillis)
    assert(due == Vector(kitchen))
    // Five more minutes and neither reply has come: nothing is queued twice.
    val (stuck, due2) = loaded(later, now + 2 * FeedModel.TrendMillis)
    assert(due2.isEmpty)
    assert(stuck.pendingTrends == Set(kitchen.id, loft.id))
    // Once both answer, the next reload asks for both again.
    val answered = replied(stuck)
    assert(answered.pendingTrends.isEmpty)
    assert(loaded(answered, now + 3 * FeedModel.TrendMillis)._2 == Vector(kitchen, loft))
  }

  test("reset forgets the trends still loading, and a reply from before it leaves the new ones alone") {
    val (first, _) = loaded(FeedModel.Initial, now)
    val reset = first.reset
    assert(reset.pendingTrends.isEmpty)
    val (fresh, due) = loaded(reset, now + 1000L)
    assert(due == Vector(kitchen, loft))
    val late = fresh.finishTrend(first.generation, kitchen.id, Left(LoadFailure.Cancelled))
    assert(late.pendingTrends == Set(kitchen.id, loft.id))
  }

  test("the reply for a room that left the list still ends its pending load") {
    val (first, _) = loaded(FeedModel.Initial, now)
    val (busy, gen) = started(first)
    val (onlyLoft, _) = busy.finishRooms(gen, Right(Vector(loft)), now + 60000L)
    val done = onlyLoft.finishTrend(gen, kitchen.id, Right(Vector(Point(now, 20))))
    assert(done.pendingTrends == Set(loft.id))
    assert(done.state.trends.isEmpty)
  }

  test("reset drops replies meant for the old server address") {
    val (busy, gen) = started(FeedModel.Initial)
    val reset = busy.reset
    assert(reset.generation == gen + 1)
    assert(!reset.state.refreshing)
    val (stale, due) = reset.finishRooms(gen, Right(Vector(kitchen)), now)
    assert(stale == reset && due.isEmpty)
    assert(reset.finishTrend(gen, kitchen.id, Right(Vector.empty)) == reset)
  }

  test("a load is due before the first one and again a minute after the last one started") {
    assert(FeedModel.Initial.isDue(now))
    assert(FeedModel.Initial.refreshDelay(now) == 0L)
    val (busy, gen) = started(FeedModel.Initial)
    val (loaded, _) = busy.finishRooms(gen, Right(Vector(kitchen)), now + 2000L)
    assert(!loaded.isDue(now + 59999L))
    assert(loaded.isDue(now + 60000L))
    assert(loaded.isDue(now - 1000L))
    assert(loaded.reset.isDue(now + 1000L))
  }

  test("a screen back after a long time loads once, and the timer then waits a full minute, not a second") {
    val (first, _) = loaded(FeedModel.Initial, now)
    val back = now + 75000L
    assert(first.isDue(back))
    val (busy, _) = first.beginRefresh(back).get
    assert(!busy.isDue(back))
    assert(busy.refreshDelay(back) == FeedModel.RefreshMillis)
    assert(busy.refreshDelay(back + 15000L) == 45000L)
  }

  test("a failed load counts, so a rotation while the server is down does not ask again at once") {
    val (first, _) = loaded(FeedModel.Initial, now)
    val (busy, gen) = first.beginRefresh(now + 120000L).get
    val (failed, _) = busy.finishRooms(gen, Left(LoadFailure.Http(503, None)), now + 120100L)
    assert(failed.state.loadedAtMillis == Some(now))
    val rotated = now + 125000L
    assert(!failed.isDue(rotated))
    assert(failed.refreshDelay(rotated) == 55000L)
    assert(failed.isDue(now + 180000L))
  }

  test("accents follow the sorted place of each room") {
    val (busy, gen) = started(FeedModel.Initial)
    val (loaded, _) = busy.finishRooms(gen, Right(Vector(kitchen, loft)), now)
    assert(loaded.state.accent(loft.id) == Palette.accent(1))
    assert(loaded.state.accent(RoomId("hubs/h/sensors/gone")) == Palette.Neutral)
  }

class ChartModelTest extends UniTest:
  private val now = 1796223845000L
  private val key = ChartKey(RoomId("hubs/h/sensors/k"), Gauge.Temperature, Window.Hour)
  private val shown = ChartModel.Empty.watchedBy(screen = true)

  test("an empty chart needs nothing; a new key needs a load") {
    assert(!shown.needsLoad(now, force = true))
    val selected = shown.select(key)
    assert(selected.needsLoad(now, force = false))
    assert(selected.snapshot == ChartSnapshot(Vector.empty, LoadStatus.Loading))
  }

  test("a reply lands only for the newest request of the current key") {
    val (loading, id) = shown.select(key).begin
    assert(!loading.needsLoad(now, force = true))
    val points = Vector(Point(now, 20))
    val ready = loading.finish(id, Right(points), now)
    assert(ready.snapshot == ChartSnapshot(points, LoadStatus.Ready))
    assert(ready.finish(id, Right(Vector.empty), now) == ready)
    val other = loading.select(key.copy(window = Window.Week))
    assert(other.finish(id, Right(points), now).snapshot.points.isEmpty)
  }

  test("a ready chart reloads when forced or older than its window allows, keeping its points meanwhile") {
    val (loading, id) = shown.select(key).begin
    val points = Vector(Point(now, 20))
    val ready = loading.finish(id, Right(points), now)
    assert(!ready.needsLoad(now + 1000L, force = false))
    assert(ready.needsLoad(now + 1000L, force = true))
    assert(ready.needsLoad(now + Window.Hour.staleAfterMillis, force = false))
    val (reloading, _) = ready.begin
    assert(reloading.snapshot == ChartSnapshot(points, LoadStatus.Loading))
  }

  test("a chart loaded in the future of a clock that went back reloads") {
    val (loading, id) = shown.select(key).begin
    val ready = loading.finish(id, Right(Vector(Point(now, 20))), now)
    assert(ready.needsLoad(now - 3600000L + 120000L, force = false))
    assert(ready.needsLoad(now - 1000L, force = false))
    assert(!ready.needsLoad(now + 1000L, force = false))
  }

  test("clear forgets the key and drops a reply that was in flight") {
    val (loading, id) = shown.select(key).begin
    val cleared = loading.clear
    assert(cleared.key == None && !cleared.needsLoad(now, force = true))
    val (again, nextId) = cleared.select(key).begin
    assert(nextId != id)
    assert(again.finish(id, Right(Vector(Point(now, 1))), now) == again)
  }

  test("a failure is shown, keeps old points, and is retried") {
    val (loading, id) = shown.select(key).begin
    val failed = loading.finish(id, Left(LoadFailure.TimedOut), now)
    assert(failed.snapshot.status == LoadStatus.Failed(LoadFailure.TimedOut))
    assert(failed.needsLoad(now, force = false))
    assert(failed.select(key) == failed)
  }

  test("a chart no screen shows never loads, failed or stale, and keeps its points for its screen's return") {
    val (loading, id) = shown.select(key).begin
    val points = Vector(Point(now, 20))
    val ready = loading.finish(id, Right(points), now)
    val hidden = ready.watchedBy(screen = false)
    assert(!hidden.needsLoad(now + Window.Week.staleAfterMillis, force = false))
    assert(!hidden.needsLoad(now, force = true))
    val (retry, retryId) = ready.begin
    val failedHidden = retry.finish(retryId, Left(LoadFailure.Http(500, None)), now).watchedBy(screen = false)
    assert(!failedHidden.needsLoad(now + 1000L, force = false))
    val back = hidden.watchedBy(screen = true)
    assert(back.snapshot == ChartSnapshot(points, LoadStatus.Ready))
    assert(back.needsLoad(now + Window.Hour.staleAfterMillis, force = false))
    assert(!ChartModel.Empty.select(key).needsLoad(now, force = false))
    assert(!hidden.select(key.copy(window = Window.Day)).watched)
    assert(back.clear.watched)
  }

class RoomsScreenTest extends UniTest:
  private val utc = ZoneId.of("UTC")
  private val base = BaseUrl.Default
  private val room = Room(RoomId("hubs/h/sensors/k"), "hubs/h", "k", "M", Vector.empty)
  private val at = 1796223845000L

  private def state(status: LoadStatus, rooms: Vector[Room], loadedAt: Option[Long]): FeedState =
    FeedState(rooms, Map.empty, status, loadedAt, refreshing = false)

  test("first load shows a loading line naming the server") {
    assert(RoomsScreen.of(FeedModel.Empty, base, utc) == RoomsScreen.Loading("Loading the rooms from http://10.0.2.2:5175."))
  }

  test("a first failure fills the screen with the reason and what to do") {
    RoomsScreen.of(state(LoadStatus.Failed(LoadFailure.Unreachable), Vector.empty, None), base, utc) match
      case RoomsScreen.Notice(message, actions) =>
        assert(message.title == "Cannot reach the server")
        assert(message.detail.contains("10.0.2.2"))
        assert(message.detail.contains("CHILLMATE_PANEL_HOST=0.0.0.0"))
        assert(actions == Vector(Action.Retry, Action.Settings))
      case other => fail(s"unexpected $other")
  }

  test("the local network failure offers the permission button") {
    RoomsScreen.of(state(LoadStatus.Failed(LoadFailure.NeedsLocalNetwork), Vector.empty, None), base, utc) match
      case RoomsScreen.Notice(_, actions) => assert(actions.head == Action.AllowLocalNetwork)
      case other                          => fail(s"unexpected $other")
  }

  test("a failed refresh over shown rows becomes a banner with the time of the rows") {
    val screen = RoomsScreen.of(state(LoadStatus.Failed(LoadFailure.Http(404, None)), Vector(room), Some(at)), base, utc)
    assert(screen == RoomsScreen.Cards(Some("The last refresh failed: HTTP 404. Showing readings from 15:04.")))
    val down = RoomsScreen.of(state(LoadStatus.Failed(LoadFailure.Http(502, None)), Vector(room), Some(at)), base, utc)
    assert(down == RoomsScreen.Cards(
      Some("The last refresh failed: the API did not answer (HTTP 502). Showing readings from 15:04.")
    ))
  }

  test("no sensors is its own message; rows with no failure are plain cards") {
    RoomsScreen.of(state(LoadStatus.Ready, Vector.empty, Some(at)), base, utc) match
      case RoomsScreen.Notice(message, _) => assert(message == RoomsScreen.NoSensors)
      case other                          => fail(s"unexpected $other")
    assert(RoomsScreen.of(state(LoadStatus.Ready, Vector(room), Some(at)), base, utc) == RoomsScreen.Cards(None))
    assert(RoomsScreen.of(state(LoadStatus.Loading, Vector(room), Some(at)), base, utc) == RoomsScreen.Cards(None))
  }

  test("every failure has a title, a detail, and a short form") {
    val all = Vector(
      LoadFailure.Offline,
      LoadFailure.NeedsLocalNetwork,
      LoadFailure.Unreachable,
      LoadFailure.TimedOut,
      LoadFailure.HostRejected,
      LoadFailure.NameRejected,
      LoadFailure.Http(404, Some("No such hub.")),
      LoadFailure.Http(500, None),
      LoadFailure.BadDocument,
      LoadFailure.TooLarge,
      LoadFailure.BadAddress,
      LoadFailure.Cancelled,
    )
    all.foreach { failure =>
      val message = StatusText.failure(failure, base)
      assert(message.title.nonEmpty && message.detail.nonEmpty && StatusText.short(failure).nonEmpty)
    }
    assert(StatusText.failure(LoadFailure.Http(404, Some("No such hub.")), base).detail == "No such hub.")
    assert(StatusText.failure(LoadFailure.HostRejected, base).detail.contains("Use the dashboard's port"))
  }

  test("a 5xx with no problem document points at the API container, not at the address") {
    val down = StatusText.failure(LoadFailure.Http(502, None), base)
    assert(down.title == "The API behind the dashboard did not answer")
    assert(down.detail.contains("HTTP 502") && down.detail.contains("docker compose ps"))
    assert(!down.detail.contains("is the chillmate dashboard"))
    assert(StatusText.failure(LoadFailure.Http(500, None), base).title == down.title)
    val apiError = StatusText.failure(LoadFailure.Http(500, Some("The store failed.")), base)
    assert(apiError == Message("The server answered HTTP 500", "The store failed."))
    assert(StatusText.short(LoadFailure.Http(500, Some("The store failed."))) == "HTTP 500")
    val missing = StatusText.failure(LoadFailure.Http(404, None), base)
    assert(missing.detail == "Check that http://10.0.2.2:5175 is the chillmate dashboard or API.")
    assert(StatusText.short(LoadFailure.Http(503, None)) == "the API did not answer (HTTP 503)")
  }

  test("the connection test counts hubs and sensors in words") {
    assert(StatusText.reached(Directory(1, Vector(room))) == "Reached the API: 1 hub, 1 sensor.")
    assert(StatusText.reached(Directory(0, Vector.empty)) == "Reached the API: 0 hubs, 0 sensors.")
  }

class ProbeModelTest extends UniTest:
  private val home = BaseUrl.Default
  private val other = BaseUrl.parse("http://127.0.0.1:5175").toOption.get
  private val room = Room(RoomId("hubs/h/sensors/k"), "hubs/h", "k", "M", Vector.empty)

  test("a test shows that it runs, then its result, for the address it read") {
    val (running, id) = ProbeModel.Initial.begin(home).get
    assert(running.state.line == Some(("Reading http://10.0.2.2:5175 …", Palette.Muted)))
    val done = running.finish(id, Right(Directory(1, Vector(room))))
    assert(done.state == ProbeState.Done(home, Right(Directory(1, Vector(room)))))
    assert(done.state.line == Some(("Reached the API: 1 hub, 1 sensor.", Palette.Live)))
    val failed = running.finish(id, Left(LoadFailure.Unreachable)).state.line
    assert(failed.exists((words, colour) => words.startsWith("Cannot reach the server. ") && colour == Palette.Silent))
    assert(ProbeModel.Initial.state.line == None)
  }

  test("the same address while a test runs is ignored; another address replaces it and drops its reply") {
    val (running, first) = ProbeModel.Initial.begin(home).get
    assert(running.begin(home) == None)
    val (replaced, second) = running.begin(other).get
    assert(second != first)
    assert(replaced.finish(first, Right(Directory(1, Vector.empty))) == replaced)
    val done = replaced.finish(second, Left(LoadFailure.TimedOut))
    assert(done.state == ProbeState.Done(other, Left(LoadFailure.TimedOut)))
    assert(done.begin(other).isDefined)
  }

  test("clear forgets the test and drops a reply still on its way") {
    val (running, id) = ProbeModel.Initial.begin(home).get
    val cleared = running.clear
    assert(cleared.state == ProbeState.Idle)
    assert(cleared.finish(id, Right(Directory(0, Vector.empty))) == cleared)
  }

class DetailTextTest extends UniTest:
  private val now = 1796223845000L
  private val room = RoomTest.room(Some(3d), now, Map(Gauge.Temperature -> 18.84))

  private def state(status: LoadStatus, rooms: Vector[Room], loadedAt: Option[Long]): FeedState =
    FeedState(rooms, Map.empty, status, loadedAt, refreshing = false)

  test("a sensor restored before any rooms loaded says Loading, then why the load failed") {
    assert(DetailText.heard(None, FeedModel.Empty, now) == ("Loading", Palette.Muted))
    val failed = state(LoadStatus.Failed(LoadFailure.Unreachable), Vector.empty, None)
    assert(DetailText.heard(None, failed, now) == ("Not loaded: the server did not answer", Palette.Silent))
    // A retry under way keeps the failure on screen until it answers.
    assert(DetailText.heard(None, failed.copy(refreshing = true), now)._1 == "Not loaded: the server did not answer")
  }

  test("a sensor that left the list says so, even while a later refresh fails") {
    assert(DetailText.heard(None, state(LoadStatus.Ready, Vector.empty, Some(now)), now)._1 == DetailText.Gone)
    val failed = state(LoadStatus.Failed(LoadFailure.TimedOut), Vector.empty, Some(now))
    assert(DetailText.heard(None, failed, now)._1 == DetailText.Gone)
  }

  test("a listed sensor gives its heard line, coloured by how fresh it is") {
    val ready = state(LoadStatus.Ready, Vector(room), Some(now))
    assert(DetailText.heard(Some(room), ready, now) == (CardText.heard(room, now), Palette.Muted))
    val late = DetailText.heard(Some(room), ready, now + 10L * 60000L)
    assert(late._2 == Palette.Late)
  }

  test("the chart note: loading, failed, empty, and nothing over a chart") {
    val points = Vector(Point(now, 20))
    assert(DetailText.note(ChartSnapshot(Vector.empty, LoadStatus.Loading)) == "Loading the history.")
    assert(DetailText.note(ChartSnapshot(Vector.empty, LoadStatus.Ready)) == "No samples in this window yet.")
    assert(DetailText.note(ChartSnapshot(points, LoadStatus.Loading)) == "")
    assert(DetailText.note(ChartSnapshot(points, LoadStatus.Ready)) == "")
    assert(DetailText.note(ChartSnapshot(points, LoadStatus.Failed(LoadFailure.Offline))) ==
      "The history did not load: you are offline.")
  }
