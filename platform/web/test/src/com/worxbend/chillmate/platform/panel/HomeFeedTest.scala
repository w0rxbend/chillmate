package com.worxbend.chillmate.platform.panel

import PanelTestSupport.flushMicrotasks
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.scalajs.concurrent.JSExecutionContext
import utest.*

object HomeFeedTest extends TestSuite:
  private given ExecutionContext = JSExecutionContext.queue

  private val BaseNow: Double = PanelTestSupport.Now

  private def room(name: String, temp: Double = 21d): Room =
    PanelTestSupport.room(name, temperature = temp, ageSeconds = 10d)

  val tests: Tests = Tests {
    test("start is idempotent and stop clears registered intervals and suppresses late replies") {
      var nextId = 0
      var registered = Vector.empty[(Int, Double, () => Unit)]
      var cleared = Vector.empty[Int]
      val roomsPromise = Promise[Either[LoadFailure, Vector[Room]]]()
      var roomCalls = 0
      var updates = Vector.empty[FeedState]

      val feed = HomeFeed(
        state => updates = updates :+ state,
        FeedRuntime(
          rooms = Some { () =>
            roomCalls += 1
            roomsPromise.future
          },
          history = Some((_, _, _, _) => Future.successful(Right(Vector.empty))),
          clock = () => BaseNow,
          setInterval = (fn, ms) => {
            nextId += 1
            registered = registered :+ (nextId, ms, fn)
            nextId
          },
          clearInterval = id => cleared = cleared :+ id,
        ),
      )

      feed.start()
      feed.start()
      assert(registered.length == 2)
      assert(roomCalls == 1)

      feed.stop()
      assert(cleared == Vector(1, 2))
      // Stopping again is a no-op
      feed.stop()
      assert(cleared == Vector(1, 2))

      // Late reply from before stop is dropped
      roomsPromise.success(Right(Vector(room("hall"))))
      flushMicrotasks().map { _ =>
        assert(updates.isEmpty)
        assert(feed.state.rooms.isEmpty)
      }
    }

    test("out-of-order room refreshes drop stale replies") {
      val first = Promise[Either[LoadFailure, Vector[Room]]]()
      val second = Promise[Either[LoadFailure, Vector[Room]]]()
      var calls = 0
      val hallOld = room("hall", 18d)
      val hallNew = room("hall", 23d)

      val feed = HomeFeed(
        _ => (),
        FeedRuntime(
          rooms = Some { () =>
            calls += 1
            if calls == 1 then first.future else second.future
          },
          history = Some((_, _, _, _) => Future.successful(Right(Vector.empty))),
          clock = () => BaseNow,
        ),
      )

      feed.refresh()
      feed.refresh()

      second.success(Right(Vector(hallNew)))
      flushMicrotasks()
        .flatMap { _ =>
          assert(feed.state.rooms == Vector(hallNew))
          first.success(Right(Vector(hallOld)))
          flushMicrotasks()
        }
        .map { _ =>
          assert(feed.state.rooms == Vector(hallNew))
        }
    }

    test("out-of-order trend loads drop stale replies") {
      val trend1 = Promise[Either[LoadFailure, Vector[Point]]]()
      val trend2 = Promise[Either[LoadFailure, Vector[Point]]]()
      val hall = room("hall")
      var historyCalls = 0

      val feed = HomeFeed(
        _ => (),
        FeedRuntime(
          rooms = Some(() => Future.successful(Right(Vector(hall)))),
          history = Some { (_, _, _, _) =>
            historyCalls += 1
            if historyCalls == 1 then trend1.future else trend2.future
          },
          clock = () => BaseNow,
        ),
      )

      // Refresh #1 starts trend1 (cadence 0 % 5 == 0)
      feed.refresh()
      flushMicrotasks()
        .flatMap { _ =>
          assert(historyCalls == 1)
          // Refresh #2 sees hall still has no cached trend yet, so it starts trend2
          feed.refresh()
          flushMicrotasks()
        }
        .flatMap { _ =>
          assert(historyCalls == 2)
          // Newer trend2 completes first
          trend2.success(Right(Vector(Point(2d, 22d))))
          flushMicrotasks()
        }
        .flatMap { _ =>
          assert(feed.state.trends.get(hall.id) == Some(Vector(Point(2d, 22d))))
          // Older trend1 completes late and must be dropped
          trend1.success(Right(Vector(Point(1d, 15d))))
          flushMicrotasks()
        }
        .map { _ =>
          assert(feed.state.trends.get(hall.id) == Some(Vector(Point(2d, 22d))))
        }
    }

    test("skips loadTrends when due is empty and prunes removed rooms from trends") {
      val hall = room("hall")
      val kitchen = room("kitchen")
      var currentRooms = Vector(hall, kitchen)
      var historyCalls = Vector.empty[RoomId]
      var notifications = 0

      val feed = HomeFeed(
        _ => notifications += 1,
        FeedRuntime(
          rooms = Some(() => Future.successful(Right(currentRooms))),
          history = Some { (r, _, _, _) =>
            historyCalls = historyCalls :+ r.id
            Future.successful(Right(Vector(Point(BaseNow, 21d))))
          },
          clock = () => BaseNow,
        ),
      )

      // First successful refresh loads trends for both rooms
      feed.refresh()
      flushMicrotasks()
        .flatMap { _ =>
          assert(historyCalls == Vector(hall.id, kitchen.id))
          assert(feed.state.trends.keySet == Set(hall.id, kitchen.id))
          val notifsAfterFirst = notifications
          // Second refresh: all rooms already have trends and cadence is 1 % 5 != 0 -> skips loadTrends
          feed.refresh()
          flushMicrotasks().map(_ => notifsAfterFirst)
        }
        .flatMap { notifsAfterFirst =>
          assert(historyCalls.length == 2)
          assert(notifications == notifsAfterFirst + 1)
          // Third refresh: kitchen removed -> pruned from trends, still skips loadTrends
          currentRooms = Vector(hall)
          feed.refresh()
          flushMicrotasks()
        }
        .map { _ =>
          assert(feed.state.trends.keySet == Set(hall.id))
          assert(historyCalls.length == 2)
        }
    }

    test("failed refreshes do not advance the trend cadence") {
      val hall = room("hall")
      var shouldFail = true
      var historyCalls = 0

      val feed = HomeFeed(
        _ => (),
        FeedRuntime(
          rooms = Some { () =>
            if shouldFail then Future.successful(Left(LoadFailure(Some(502))))
            else Future.successful(Right(Vector(hall)))
          },
          history = Some { (_, _, _, _) =>
            historyCalls += 1
            Future.successful(Right(Vector(Point(BaseNow, 20d))))
          },
          clock = () => BaseNow,
        ),
      )

      // Consecutive failed refreshes must NOT consume cadence slots
      feed.refresh()
      flushMicrotasks()
        .flatMap { _ =>
          feed.refresh()
          flushMicrotasks()
        }
        .flatMap { _ =>
          assert(feed.state.status == LoadStatus.Failed(LoadFailure(Some(502))))
          assert(historyCalls == 0)
          // First successful refresh is still cadence 0 (0 % 5 == 0) -> loads trends
          shouldFail = false
          feed.refresh()
          flushMicrotasks()
        }
        .map { _ =>
          assert(feed.state.status == LoadStatus.Ready)
          assert(historyCalls == 1)
        }
    }

    test("refresh failure after a successful load retains rooms, trends, and loadedAtMillis") {
      val hall = room("hall", 21.5)
      val trend = Vector(Point(BaseNow, 21.5))
      var shouldFail = false
      var currentNow = BaseNow

      val feed = HomeFeed(
        _ => (),
        FeedRuntime(
          rooms = Some { () =>
            if shouldFail then Future.successful(Left(LoadFailure(Some(503))))
            else Future.successful(Right(Vector(hall)))
          },
          history = Some((_, _, _, _) => Future.successful(Right(trend))),
          clock = () => currentNow,
        ),
      )

      feed.refresh()
      flushMicrotasks()
        .flatMap { _ =>
          assert(feed.state.status == LoadStatus.Ready)
          assert(feed.state.rooms == Vector(hall))
          assert(feed.state.trends == Map(hall.id -> trend))
          assert(feed.state.loadedAtMillis == Some(BaseNow))

          shouldFail = true
          currentNow = BaseNow + 60000d
          feed.refresh()
          flushMicrotasks()
        }
        .map { _ =>
          assert(feed.state.status == LoadStatus.Failed(LoadFailure(Some(503))))
          assert(feed.state.rooms == Vector(hall))
          assert(feed.state.trends == Map(hall.id -> trend))
          assert(feed.state.loadedAtMillis == Some(BaseNow))
          assert(feed.state.nowMillis == BaseNow + 60000d)
        }
    }

    test("a failed trend reload retains the previously cached trend for that room") {
      val hall = room("hall", 21d)
      val initialTrend = Vector(Point(BaseNow, 21d))
      var failTrends = false
      var historyCalls = 0

      val feed = HomeFeed(
        _ => (),
        FeedRuntime(
          rooms = Some(() => Future.successful(Right(Vector(hall)))),
          history = Some { (_, _, _, _) =>
            historyCalls += 1
            if failTrends then Future.successful(Left(LoadFailure(Some(500))))
            else Future.successful(Right(initialTrend))
          },
          clock = () => BaseNow,
        ),
      )

      def doRefresh(): Future[Unit] =
        feed.refresh()
        flushMicrotasks()

      // Refresh 1 (cadence 0) loads initialTrend; refreshes 2..5 advance cadence to 4;
      // refresh 6 (cadence 5 % 5 == 0) reloads trends and fails -> old trend must stay.
      doRefresh()
        .flatMap(_ => doRefresh())
        .flatMap(_ => doRefresh())
        .flatMap(_ => doRefresh())
        .flatMap(_ => doRefresh())
        .flatMap { _ =>
          assert(historyCalls == 1)
          failTrends = true
          doRefresh()
        }
        .map { _ =>
          assert(historyCalls == 2)
          assert(feed.state.trends.get(hall.id) == Some(initialTrend))
        }
    }

    test("in-flight trend reply for a room removed by a newer refresh is pruned and not re-added") {
      val hall = room("hall")
      val kitchen = room("kitchen")
      var currentRooms = Vector(hall, kitchen)
      val hallTrend = Promise[Either[LoadFailure, Vector[Point]]]()
      val kitchenTrend = Promise[Either[LoadFailure, Vector[Point]]]()

      val feed = HomeFeed(
        _ => (),
        FeedRuntime(
          rooms = Some(() => Future.successful(Right(currentRooms))),
          history = Some { (r, _, _, _) =>
            if r.id == hall.id then hallTrend.future else kitchenTrend.future
          },
          clock = () => BaseNow,
        ),
      )

      feed.refresh()
      flushMicrotasks()
        .flatMap { _ =>
          // Kitchen disappears on the second refresh; hall already lacks a trend so let's keep kitchen only in first.
          // Resolve hallTrend first? Both are part of Future.sequence(loads), so resolve them after kitchen is gone.
          currentRooms = Vector.empty
          feed.refresh()
          flushMicrotasks()
        }
        .flatMap { _ =>
          assert(feed.state.rooms.isEmpty)
          hallTrend.success(Right(Vector(Point(BaseNow, 21d))))
          kitchenTrend.success(Right(Vector(Point(BaseNow, 22d))))
          flushMicrotasks()
        }
        .map { _ =>
          assert(feed.state.trends.isEmpty)
        }
    }

    test("FeedState derives cards, accents, and summary, and tick updates nowMillis") {
      val hall = room("hall", 20d)
      val kitchen = room("kitchen", 24d)
      val state = FeedState(
        Vector(hall, kitchen),
        Map(hall.id -> Vector(Point(BaseNow, 20d))),
        LoadStatus.Ready,
        Some(BaseNow),
        BaseNow,
      )
      assert(state.cards.map(_.room.id) == Vector(hall.id, kitchen.id))
      assert(state.cards(0).accent == "#338ced")
      assert(state.cards(1).accent == "#e76624")
      assert(state.cards(0).trend == Vector(Point(BaseNow, 20d)))
      assert(state.cards(1).trend.isEmpty)
      assert(state.accentOf(hall.id) == "#338ced")
      assert(state.accentOf(kitchen.id) == "#e76624")
      assert(state.accentOf(RoomId("hubs/home/sensors/unknown")) == "#8e8a99")
      assert(state.summary.meanTemperature == Some(22d))

      var currentNow = BaseNow
      var tickFn: () => Unit = () => ()
      var intervalIdx = 0
      val feed = HomeFeed(
        _ => (),
        FeedRuntime(
          rooms = Some(() => Future.successful(Right(Vector(hall)))),
          history = Some((_, _, _, _) => Future.successful(Right(Vector.empty))),
          clock = () => currentNow,
          setInterval = (fn, _) => {
            intervalIdx += 1
            if intervalIdx == 2 then tickFn = fn
            intervalIdx
          },
          clearInterval = _ => (),
        ),
      )
      feed.start()
      flushMicrotasks().map { _ =>
        currentNow = BaseNow + 15000d
        tickFn()
        assert(feed.state.nowMillis == BaseNow + 15000d)
        feed.stop()
      }
    }

    test("failed Future from rooms settles cleanly to Failed(LoadFailure(None)) and honors generation guard") {
      val first = Promise[Either[LoadFailure, Vector[Room]]]()
      val second = Promise[Either[LoadFailure, Vector[Room]]]()
      var calls = 0
      val hall = room("hall", 21d)

      val feed = HomeFeed(
        _ => (),
        FeedRuntime(
          rooms = Some { () =>
            calls += 1
            calls match
              case 1 => Future.failed(new RuntimeException("unexpected transport throw"))
              case 2 => first.future
              case _ => second.future
          },
          history = Some((_, _, _, _) => Future.successful(Right(Vector.empty))),
          clock = () => BaseNow,
        ),
      )

      feed.refresh()
      flushMicrotasks()
        .flatMap { _ =>
          assert(feed.state.status == LoadStatus.Failed(LoadFailure(None)))
          // Start overlapping refreshes: newer succeeds, older fails with a failed Future -> stale failure is dropped
          feed.refresh()
          feed.refresh()
          second.success(Right(Vector(hall)))
          flushMicrotasks()
        }
        .flatMap { _ =>
          assert(feed.state.status == LoadStatus.Ready)
          assert(feed.state.rooms == Vector(hall))
          first.failure(new RuntimeException("stale failure"))
          flushMicrotasks()
        }
        .map { _ =>
          assert(feed.state.status == LoadStatus.Ready)
          assert(feed.state.rooms == Vector(hall))
        }
    }

    test("one room's failed history Future does not drop sibling rooms' trend updates") {
      val hall = room("hall")
      val kitchen = room("kitchen")
      val kitchenPoints = Vector(Point(BaseNow, 23d))

      val feed = HomeFeed(
        _ => (),
        FeedRuntime(
          rooms = Some(() => Future.successful(Right(Vector(hall, kitchen)))),
          history = Some { (r, _, _, _) =>
            if r.id == hall.id then Future.failed(new RuntimeException("hall boom"))
            else Future.successful(Right(kitchenPoints))
          },
          clock = () => BaseNow,
        ),
      )

      feed.refresh()
      flushMicrotasks().map { _ =>
        assert(feed.state.trends.get(kitchen.id) == Some(kitchenPoints))
        assert(feed.state.trends.get(hall.id).isEmpty)
      }
    }

    test("partial new-room trend load does not discard an in-flight full-cadence trend load for other rooms") {
      val hall = room("hall")
      val kitchen = room("kitchen")
      val loft = room("loft")
      val initialHall = Vector(Point(BaseNow, 20d))
      val initialKitchen = Vector(Point(BaseNow, 21d))
      val updatedHall = Vector(Point(BaseNow + 60000d, 20.5))
      val updatedKitchen = Vector(Point(BaseNow + 60000d, 21.5))
      val loftTrend = Vector(Point(BaseNow + 60000d, 19d))

      var currentRooms = Vector(hall, kitchen)
      var cadenceFull = false
      val hallFull = Promise[Either[LoadFailure, Vector[Point]]]()
      val kitchenFull = Promise[Either[LoadFailure, Vector[Point]]]()
      val loftPartial = Promise[Either[LoadFailure, Vector[Point]]]()

      val feed = HomeFeed(
        _ => (),
        FeedRuntime(
          rooms = Some(() => Future.successful(Right(currentRooms))),
          history = Some { (r, _, _, _) =>
            if r.id == loft.id then loftPartial.future
            else if !cadenceFull then
              Future.successful(Right(if r.id == hall.id then initialHall else initialKitchen))
            else if r.id == hall.id then hallFull.future
            else kitchenFull.future
          },
          clock = () => BaseNow,
        ),
      )

      def doRefresh(): Future[Unit] =
        feed.refresh()
        flushMicrotasks()

      // Refresh 1 (cadence 0) seeds hall & kitchen trends; refreshes 2..5 advance cadence to 4.
      doRefresh()
        .flatMap(_ => doRefresh())
        .flatMap(_ => doRefresh())
        .flatMap(_ => doRefresh())
        .flatMap(_ => doRefresh())
        .flatMap { _ =>
          assert(feed.state.trends == Map(hall.id -> initialHall, kitchen.id -> initialKitchen))
          // Refresh 6 (cadence 5 % 5 == 0) starts in-flight full-cadence load for hall & kitchen
          cadenceFull = true
          doRefresh()
        }
        .flatMap { _ =>
          // Refresh 7 (cadence 6 % 5 != 0) introduces loft -> starts partial trend load for loft only
          currentRooms = Vector(hall, kitchen, loft)
          doRefresh()
        }
        .flatMap { _ =>
          loftPartial.success(Right(loftTrend))
          flushMicrotasks()
        }
        .flatMap { _ =>
          assert(feed.state.trends.get(loft.id) == Some(loftTrend))
          // Now the earlier full-cadence load for hall & kitchen completes and must NOT be discarded
          hallFull.success(Right(updatedHall))
          kitchenFull.success(Right(updatedKitchen))
          flushMicrotasks()
        }
        .map { _ =>
          assert(feed.state.trends.get(hall.id) == Some(updatedHall))
          assert(feed.state.trends.get(kitchen.id) == Some(updatedKitchen))
          assert(feed.state.trends.get(loft.id) == Some(loftTrend))
        }
    }

    test("in-flight trend load from before stop is rejected after stop") {
      val hall = room("hall")
      val pending = Promise[Either[LoadFailure, Vector[Point]]]()
      var updatesAfterStop = 0
      var stopped = false

      val feed = HomeFeed(
        _ => if stopped then updatesAfterStop += 1,
        FeedRuntime(
          rooms = Some(() => Future.successful(Right(Vector(hall)))),
          history = Some((_, _, _, _) => pending.future),
          clock = () => BaseNow,
          setInterval = (_, _) => 1,
          clearInterval = _ => (),
        ),
      )

      feed.start()
      flushMicrotasks()
        .flatMap { _ =>
          feed.stop()
          stopped = true
          pending.success(Right(Vector(Point(BaseNow, 21d))))
          flushMicrotasks()
        }
        .map { _ =>
          assert(updatesAfterStop == 0)
          assert(feed.state.trends.isEmpty)
        }
    }

    test("HomeFeed accepts FeedRuntime for grouped I/O and timer callbacks") {
      val hall = room("hall", 22d)
      val runtime = FeedRuntime(
        rooms = Some(() => Future.successful(Right(Vector(hall)))),
        history = Some((_, _, _, _) => Future.successful(Right(Vector(Point(BaseNow, 22d))))),
        clock = () => BaseNow,
        setInterval = (_, _) => 1,
        clearInterval = _ => (),
      )
      val feed = HomeFeed(_ => (), runtime)
      feed.start()
      flushMicrotasks().map { _ =>
        assert(feed.state.rooms == Vector(hall))
        assert(feed.state.trends.get(hall.id) == Some(Vector(Point(BaseNow, 22d))))
        feed.stop()
      }
    }

    test("HomeLoad.roomsWith sorts rooms by hub then RoomId and propagates failures") {
      val hubs = Vector(
        HubRow("hubs/west", "http://west.local/metrics", "2026-12-04T12:00:00Z", "2026-12-04T12:00:00Z"),
        HubRow("hubs/east", "http://east.local/metrics", "2026-12-04T12:00:00Z", "2026-12-04T12:00:00Z"),
      )
      val byHub = Map(
        "hubs/west" -> Vector(
          SensorRow("hubs/west/sensors/z", "z", "m1", Seq.empty),
          SensorRow("hubs/west/sensors/a", "a", "m2", Seq.empty),
        ),
        "hubs/east" -> Vector(
          SensorRow("hubs/east/sensors/b", "b", "m3", Seq.empty)
        ),
      )
      val sorted = HomeLoad.roomsWith(
        () => Future.successful(Right(hubs)),
        hub => Future.successful(Right(byHub(hub))),
      )
      val failedHub = HomeLoad.roomsWith(
        () => Future.successful(Left(LoadFailure(Some(503)))),
        _ => Future.successful(Right(Vector.empty)),
      )
      val failedSensor = HomeLoad.roomsWith(
        () => Future.successful(Right(hubs)),
        hub =>
          if hub == "hubs/east" then Future.successful(Left(LoadFailure(Some(502))))
          else Future.successful(Right(byHub(hub))),
      )
      for
        ok <- sorted
        hubErr <- failedHub
        sensorErr <- failedSensor
      yield
        assert(
          ok.map(_.map(_.id)) == Right(
            Vector(
              RoomId("hubs/east/sensors/b"),
              RoomId("hubs/west/sensors/a"),
              RoomId("hubs/west/sensors/z"),
            )
          )
        )
        assert(hubErr == Left(LoadFailure(Some(503))))
        assert(sensorErr == Left(LoadFailure(Some(502))))
    }

    test("HomeLoad.historyWith builds SampleQuery and decodes sorted points, and onResult settles failures") {
      val hall = room("hall")
      var capturedQuery = Option.empty[SampleQuery]
      val samples = Vector(
        SampleRow("s2", "mijia_temperature_celsius", 22d, "2026-12-04T12:05:00Z", "c"),
        SampleRow("s1", "mijia_temperature_celsius", 20d, "2026-12-04T12:00:00Z", "c"),
      )
      var settledOk = Option.empty[Either[LoadFailure, Int]]
      var settledFail = Option.empty[Either[LoadFailure, Int]]
      HomeLoad.onResult(Future.successful(Right(7)))(outcome => settledOk = Some(outcome))
      HomeLoad.onResult(Future.failed[Either[LoadFailure, Int]](new RuntimeException("boom")))(outcome =>
        settledFail = Some(outcome)
      )

      val loaded = HomeLoad.historyWith(hall, Gauge.Temperature, Window.Day, BaseNow) { query =>
        capturedQuery = Some(query)
        Future.successful(Right(samples))
      }
      for
        points <- loaded
        _ <- flushMicrotasks()
      yield
        assert(capturedQuery.map(q => (q.hub, q.sensor, q.gauge)) == Some((hall.hub, hall.id, Gauge.Temperature)))
        assert(points.map(_.map(_.value)) == Right(Vector(20d, 22d)))
        assert(settledOk == Some(Right(7)))
        assert(settledFail == Some(Left(LoadFailure(None))))
    }

    test("synchronous NonFatal throw from rooms settles cleanly without escaping start and allows recovery") {
      val hall = room("hall", 21.5)
      var calls = 0
      var registered = Vector.empty[Int]
      var cleared = Vector.empty[Int]
      var directSettled = Option.empty[Either[LoadFailure, Int]]

      HomeLoad.onResult[Int](throw new RuntimeException("sync onResult boom"))(outcome => directSettled = Some(outcome))

      val feed = HomeFeed(
        _ => (),
        FeedRuntime(
          rooms = Some { () =>
            calls += 1
            if calls == 1 then throw new RuntimeException("sync rooms boom")
            else Future.successful(Right(Vector(hall)))
          },
          history = Some((_, _, _, _) => Future.successful(Right(Vector.empty))),
          clock = () => BaseNow,
          setInterval = (_, _) => {
            val id = registered.length + 1
            registered = registered :+ id
            id
          },
          clearInterval = id => cleared = cleared :+ id,
        ),
      )

      feed.start()
      assert(registered == Vector(1, 2))
      assert(cleared.isEmpty)

      flushMicrotasks()
        .flatMap { _ =>
          assert(directSettled == Some(Left(LoadFailure(None))))
          assert(feed.state.status == LoadStatus.Failed(LoadFailure(None)))
          assert(feed.state.rooms.isEmpty)
          feed.refresh()
          flushMicrotasks()
        }
        .map { _ =>
          assert(feed.state.status == LoadStatus.Ready)
          assert(feed.state.rooms == Vector(hall))
          feed.stop()
          assert(cleared == Vector(1, 2))
        }
    }

    test("synchronous NonFatal throw from history loader does not drop sibling rooms' trend updates") {
      val hall = room("hall")
      val kitchen = room("kitchen")
      val kitchenPoints = Vector(Point(BaseNow, 23d))

      val feed = HomeFeed(
        _ => (),
        FeedRuntime(
          rooms = Some(() => Future.successful(Right(Vector(hall, kitchen)))),
          history = Some { (r, _, _, _) =>
            if r.id == hall.id then throw new RuntimeException("sync hall boom")
            else Future.successful(Right(kitchenPoints))
          },
          clock = () => BaseNow,
        ),
      )

      feed.refresh()
      flushMicrotasks().map { _ =>
        assert(feed.state.trends.get(kitchen.id) == Some(kitchenPoints))
        assert(feed.state.trends.get(hall.id).isEmpty)
      }
    }

    test("start clears refresh interval and suppresses cleanup errors when tick registration throws") {
      val hall = room("hall")
      var failTick = true
      var nextId = 0
      var cleared = Vector.empty[Int]
      val primaryErr = new RuntimeException("tick setInterval boom")

      val feed = HomeFeed(
        _ => (),
        FeedRuntime(
          rooms = Some(() => Future.successful(Right(Vector(hall)))),
          history = Some((_, _, _, _) => Future.successful(Right(Vector.empty))),
          clock = () => BaseNow,
          setInterval = (_, ms) => {
            if failTick && ms == HomeFeed.TickMillis then throw primaryErr
            nextId += 1
            nextId
          },
          clearInterval = id => cleared = cleared :+ id,
        ),
      )

      val caught =
        try
          feed.start()
          None
        catch case err: Throwable => Some(err)

      assert(caught.contains(primaryErr))
      assert(primaryErr.getSuppressed.isEmpty)
      assert(cleared == Vector(1))

      // Feed stayed stopped after rollback, so a later start succeeds cleanly
      failTick = false
      feed.start()
      flushMicrotasks().map { _ =>
        assert(feed.state.rooms == Vector(hall))
        feed.stop()
        assert(cleared == Vector(1, 2, 3))

        // Cleanup failure during rollback is suppressed onto the primary throwable
        val primary2 = new RuntimeException("tick boom 2")
        val cleanupErr = new RuntimeException("clearInterval rollback boom")
        var cleared2 = Vector.empty[Int]
        val feed2 = HomeFeed(
          _ => (),
          FeedRuntime(
            rooms = Some(() => Future.successful(Right(Vector(hall)))),
            history = Some((_, _, _, _) => Future.successful(Right(Vector.empty))),
            clock = () => BaseNow,
            setInterval = (_, ms) => {
              if ms == HomeFeed.TickMillis then throw primary2
              else 10
            },
            clearInterval = id => {
              cleared2 = cleared2 :+ id
              throw cleanupErr
            },
          ),
        )
        val caught2 =
          try
            feed2.start()
            None
          catch case err: Throwable => Some(err)

        assert(caught2.contains(primary2))
        assert(cleared2 == Vector(10))
        assert(primary2.getSuppressed.toVector == Vector(cleanupErr))

        // Same exception instance thrown during tick registration and rollback clearInterval must not self-suppress
        val sharedRollbackErr = new RuntimeException("shared rollback boom")
        var cleared3 = Vector.empty[Int]
        val feed3 = HomeFeed(
          _ => (),
          FeedRuntime(
            rooms = Some(() => Future.successful(Right(Vector(hall)))),
            history = Some((_, _, _, _) => Future.successful(Right(Vector.empty))),
            clock = () => BaseNow,
            setInterval = (_, ms) => {
              if ms == HomeFeed.TickMillis then throw sharedRollbackErr
              else 20
            },
            clearInterval = id => {
              cleared3 = cleared3 :+ id
              throw sharedRollbackErr
            },
          ),
        )
        val caught3 =
          try
            feed3.start()
            None
          catch case err: Throwable => Some(err)

        assert(caught3.contains(sharedRollbackErr))
        assert(cleared3 == Vector(20))
        assert(sharedRollbackErr.getSuppressed.isEmpty)
      }
    }

    test("stop clears both intervals independently and suppresses a second clearInterval error") {
      val hall = room("hall")

      def buildFeed(
          failRefreshClear: Option[Throwable],
          failTickClear: Option[Throwable],
          clearedOut: Int => Unit,
      ): HomeFeed =
        var nextId = 0
        HomeFeed(
          _ => (),
          FeedRuntime(
            rooms = Some(() => Future.successful(Right(Vector(hall)))),
            history = Some((_, _, _, _) => Future.successful(Right(Vector.empty))),
            clock = () => BaseNow,
            setInterval = (_, _) => {
              nextId += 1
              nextId
            },
            clearInterval = id => {
              clearedOut(id)
              if id == 1 then failRefreshClear.foreach(throw _)
              if id == 2 then failTickClear.foreach(throw _)
            },
          ),
        )

      // Refresh clear fails, tick clear succeeds -> tick is still cleared and refresh error propagates
      val refreshErr1 = new RuntimeException("clear refresh boom")
      var cleared1 = Vector.empty[Int]
      val feed1 = buildFeed(Some(refreshErr1), None, id => cleared1 = cleared1 :+ id)
      feed1.start()
      val caught1 =
        try
          feed1.stop()
          None
        catch case err: Throwable => Some(err)
      assert(caught1.contains(refreshErr1))
      assert(cleared1 == Vector(1, 2))
      assert(refreshErr1.getSuppressed.isEmpty)

      // Both clears fail -> tick is still cleared, second error suppressed onto first, second stop is a no-op
      val refreshErr2 = new RuntimeException("clear refresh boom 2")
      val tickErr2 = new RuntimeException("clear tick boom 2")
      var cleared2 = Vector.empty[Int]
      val feed2 = buildFeed(Some(refreshErr2), Some(tickErr2), id => cleared2 = cleared2 :+ id)
      feed2.start()
      val caught2 =
        try
          feed2.stop()
          None
        catch case err: Throwable => Some(err)
      assert(caught2.contains(refreshErr2))
      assert(cleared2 == Vector(1, 2))
      assert(refreshErr2.getSuppressed.toVector == Vector(tickErr2))

      feed2.stop()
      assert(cleared2 == Vector(1, 2))

      // Refresh clear succeeds, tick clear fails -> both cleared and tick error propagates
      val tickErr3 = new RuntimeException("clear tick boom 3")
      var cleared3 = Vector.empty[Int]
      val feed3 = buildFeed(None, Some(tickErr3), id => cleared3 = cleared3 :+ id)
      feed3.start()
      val caught3 =
        try
          feed3.stop()
          None
        catch case err: Throwable => Some(err)
      assert(caught3.contains(tickErr3))
      assert(cleared3 == Vector(1, 2))
      assert(tickErr3.getSuppressed.isEmpty)

      // Both clears throw the exact same exception instance -> no self-suppression
      val sharedClearErr = new RuntimeException("shared clear boom")
      var cleared4 = Vector.empty[Int]
      val feed4 = buildFeed(Some(sharedClearErr), Some(sharedClearErr), id => cleared4 = cleared4 :+ id)
      feed4.start()
      val caught4 =
        try
          feed4.stop()
          None
        catch case err: Throwable => Some(err)
      assert(caught4.contains(sharedClearErr))
      assert(cleared4 == Vector(1, 2))
      assert(sharedClearErr.getSuppressed.isEmpty)

      flushMicrotasks()
    }

    test("stop resets trend cadence so the first successful refresh after restart reloads trends immediately") {
      val hall = room("hall", 21d)
      val trend1 = Vector(Point(BaseNow, 21d))
      val trend2 = Vector(Point(BaseNow + 60000d, 22.5))
      var historyCalls = 0
      var nextId = 0

      val feed = HomeFeed(
        _ => (),
        FeedRuntime(
          rooms = Some(() => Future.successful(Right(Vector(hall)))),
          history = Some { (_, _, _, _) =>
            historyCalls += 1
            Future.successful(Right(if historyCalls == 1 then trend1 else trend2))
          },
          clock = () => BaseNow,
          setInterval = (_, _) => {
            nextId += 1
            nextId
          },
          clearInterval = _ => (),
        ),
      )

      feed.start()
      flushMicrotasks()
        .flatMap { _ =>
          assert(historyCalls == 1)
          assert(feed.state.trends.get(hall.id) == Some(trend1))
          // Second refresh (cadence 1 % 5 != 0) skips trend fetch
          feed.refresh()
          flushMicrotasks()
        }
        .flatMap { _ =>
          assert(historyCalls == 1)
          // Stop -> Start resets refreshes = 0 so first refresh reloads trends immediately
          feed.stop()
          feed.start()
          flushMicrotasks()
        }
        .flatMap { _ =>
          assert(historyCalls == 2)
          assert(feed.state.trends.get(hall.id) == Some(trend2))
          // Next refresh after restart resumes normal cadence (1 % 5 != 0 -> skips trends)
          feed.refresh()
          flushMicrotasks()
        }
        .map { _ =>
          assert(historyCalls == 2)
          feed.stop()
        }
    }

    test("captured refresh and tick callbacks are no-ops after stop and across stop/start restart") {
      val hall = room("hall", 21d)
      var currentNow = BaseNow
      var roomCalls = 0
      var notifications = 0
      var nextId = 0
      var refreshCallbacks = Vector.empty[() => Unit]
      var tickCallbacks = Vector.empty[() => Unit]

      val feed = HomeFeed(
        _ => notifications += 1,
        FeedRuntime(
          rooms = Some { () =>
            roomCalls += 1
            Future.successful(Right(Vector(hall)))
          },
          history = Some((_, _, _, _) => Future.successful(Right(Vector(Point(BaseNow, 21d))))),
          clock = () => currentNow,
          setInterval = (fn, ms) => {
            nextId += 1
            if ms == HomeFeed.RefreshMillis then refreshCallbacks = refreshCallbacks :+ fn
            else tickCallbacks = tickCallbacks :+ fn
            nextId
          },
          clearInterval = _ => (),
        ),
      )

      feed.start()
      flushMicrotasks()
        .flatMap { _ =>
          assert(refreshCallbacks.length == 1)
          assert(tickCallbacks.length == 1)
          val refresh1 = refreshCallbacks(0)
          val tick1 = tickCallbacks(0)

          feed.stop()
          val roomCallsAtStop = roomCalls
          val notifsAtStop = notifications
          val nowAtStop = feed.state.nowMillis

          // Late callbacks firing after stop must not mutate state or notify
          currentNow = BaseNow + 15000d
          refresh1()
          tick1()
          assert(roomCalls == roomCallsAtStop)
          assert(notifications == notifsAtStop)
          assert(feed.state.nowMillis == nowAtStop)

          // Restart registers fresh callbacks in a new stopEpoch
          feed.start()
          flushMicrotasks().map(_ => (refresh1, tick1))
        }
        .flatMap { (refresh1, tick1) =>
          assert(refreshCallbacks.length == 2)
          assert(tickCallbacks.length == 2)
          val roomCallsAfterRestart = roomCalls
          val notifsAfterRestart = notifications
          val nowAfterRestart = feed.state.nowMillis

          // Stale callbacks from before stop/start must still be no-ops while the new run is active
          currentNow = BaseNow + 30000d
          refresh1()
          tick1()
          assert(roomCalls == roomCallsAfterRestart)
          assert(notifications == notifsAfterRestart)
          assert(feed.state.nowMillis == nowAfterRestart)

          // Active run's callbacks still execute normally
          tickCallbacks(1)()
          assert(feed.state.nowMillis == currentNow)
          assert(notifications == notifsAfterRestart + 1)

          refreshCallbacks(1)()
          flushMicrotasks().map(_ => roomCallsAfterRestart)
        }
        .map { roomCallsAfterRestart =>
          assert(roomCalls == roomCallsAfterRestart + 1)
          feed.stop()
          val notifsAfterSecondStop = notifications
          currentNow = BaseNow + 45000d
          refreshCallbacks(1)()
          tickCallbacks(1)()
          assert(notifications == notifsAfterSecondStop)
        }
    }
  }
