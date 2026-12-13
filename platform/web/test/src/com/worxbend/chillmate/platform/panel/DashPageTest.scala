package com.worxbend.chillmate.platform.panel

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.scalajs.concurrent.JSExecutionContext
import scala.scalajs.js
import utest.*

object DashPageTest extends TestSuite:
  private given ExecutionContext = JSExecutionContext.queue

  private val Now: Double = 1_800_000_000_000d

  private def room(name: String): Room =
    Room(
      RoomId(s"hubs/home/sensors/$name"),
      "hubs/home",
      name,
      "A4:C1:38:00:00:01",
      Vector(Reading(Gauge.Temperature, 21d, Now), Reading(Gauge.Age, 5d, Now)),
    )

  private def flushMicrotasks(): Future[Unit] =
    val done = Promise[Unit]()
    js.timers.setTimeout(0)(done.success(()))
    done.future

  val tests: Tests = Tests {
    test("initial hash selection triggers history load only when the selected room first appears in feed") {
      val hall = room("hall")
      var historyCalls = 0
      var repaints = 0
      val initial = DashSelection(Some(hall.id), Gauge.Temperature, Window.Day)

      val tracker = DashPage.SheetTracker(
        initial,
        () => repaints += 1,
        history = Some { (_, _, _, _) =>
          historyCalls += 1
          Future.successful(Right(Vector(Point(Now, 21d))))
        },
        clock = () => Now,
      )

      // Before feed arrives, nothing is requested
      assert(historyCalls == 0)

      // Feed arrives without hall -> still nothing requested
      tracker.onFeed(FeedState(Vector(room("kitchen")), Map.empty, LoadStatus.Ready, Some(Now), Now))
      assert(historyCalls == 0)

      // Feed arrives with hall -> triggers loadSheet exactly once
      tracker.onFeed(FeedState(Vector(hall), Map.empty, LoadStatus.Ready, Some(Now + 1000d), Now + 1000d))
      assert(historyCalls == 1)

      flushMicrotasks().map { _ =>
        assert(tracker.snapshot.status == LoadStatus.Ready)
        assert(tracker.snapshot.points == Vector(Point(Now, 21d)))
        assert(repaints == 1)
      }
    }

    test("monotonic sheetRequestId eliminates ABA selection races") {
      val hall = room("hall")
      val rooms = Vector(hall)
      val req1 = Promise[Either[LoadFailure, Vector[Point]]]()
      val req2 = Promise[Either[LoadFailure, Vector[Point]]]()
      val req3 = Promise[Either[LoadFailure, Vector[Point]]]()
      var calls = 0

      val tracker = DashPage.SheetTracker(
        DashSelection(None, Gauge.Temperature, Window.Day),
        () => (),
        history = Some { (_, _, _, _) =>
          calls += 1
          calls match
            case 1 => req1.future
            case 2 => req2.future
            case _ => req3.future
        },
        clock = () => Now,
      )

      val selA = DashSelection(Some(hall.id), Gauge.Temperature, Window.Day)
      val selB = DashSelection(Some(hall.id), Gauge.Temperature, Window.Week)

      // A -> B -> A
      tracker.select(selA, rooms)
      tracker.select(selB, rooms)
      tracker.select(selA, rooms)
      assert(calls == 3)

      // Stale req1 (for selA!) finishes while req3 (also for selA!) is in flight -> must be dropped
      req1.success(Right(Vector(Point(1d, 10d))))
      flushMicrotasks()
        .flatMap { _ =>
          assert(tracker.snapshot.status == LoadStatus.Loading)
          assert(tracker.snapshot.points.isEmpty)
          // req2 (for selB) finishes -> dropped
          req2.success(Right(Vector(Point(2d, 15d))))
          flushMicrotasks()
        }
        .flatMap { _ =>
          assert(tracker.snapshot.status == LoadStatus.Loading)
          // req3 (current selA) finishes -> accepted
          req3.success(Right(Vector(Point(3d, 22d))))
          flushMicrotasks()
        }
        .map { _ =>
          assert(tracker.snapshot.status == LoadStatus.Ready)
          assert(tracker.snapshot.points == Vector(Point(3d, 22d)))
        }
    }

    test("failed chart load does not retry on clock tick but retries on next room refresh") {
      val hall = room("hall")
      val rooms = Vector(hall)
      var calls = 0

      val tracker = DashPage.SheetTracker(
        DashSelection(None, Gauge.Temperature, Window.Day),
        () => (),
        history = Some { (_, _, _, _) =>
          calls += 1
          if calls == 1 then Future.successful(Left(LoadFailure(Some(502))))
          else Future.successful(Right(Vector(Point(Now, 21.5))))
        },
        clock = () => Now,
      )

      // Seed initial feed timestamp
      tracker.onFeed(FeedState(rooms, Map.empty, LoadStatus.Ready, Some(Now), Now))
      tracker.select(DashSelection(Some(hall.id), Gauge.Temperature, Window.Day), rooms)

      flushMicrotasks()
        .flatMap { _ =>
          assert(tracker.snapshot.status == LoadStatus.Failed(LoadFailure(Some(502))))
          assert(calls == 1)
          // 15s clock tick: loadedAtMillis unchanged -> does NOT retry
          tracker.onFeed(FeedState(rooms, Map.empty, LoadStatus.Ready, Some(Now), Now + 15000d))
          flushMicrotasks()
        }
        .flatMap { _ =>
          assert(calls == 1)
          // 60s room refresh: loadedAtMillis advances -> retries and succeeds
          tracker.onFeed(FeedState(rooms, Map.empty, LoadStatus.Ready, Some(Now + 60000d), Now + 60000d))
          flushMicrotasks()
        }
        .map { _ =>
          assert(calls == 2)
          assert(tracker.snapshot.status == LoadStatus.Ready)
          assert(tracker.snapshot.points == Vector(Point(Now, 21.5)))
        }
    }

    test("stale chart reply is dropped after the sheet is closed") {
      val hall = room("hall")
      val rooms = Vector(hall)
      val pending = Promise[Either[LoadFailure, Vector[Point]]]()
      var repaints = 0

      val tracker = DashPage.SheetTracker(
        DashSelection(None, Gauge.Temperature, Window.Day),
        () => repaints += 1,
        history = Some((_, _, _, _) => pending.future),
        clock = () => Now,
      )

      tracker.select(DashSelection(Some(hall.id), Gauge.Temperature, Window.Day), rooms)
      tracker.select(DashSelection(None, Gauge.Temperature, Window.Day), rooms)
      pending.success(Right(Vector(Point(Now, 21d))))

      flushMicrotasks().map { _ =>
        assert(tracker.selection.room.isEmpty)
        assert(tracker.snapshot.points.isEmpty)
        assert(repaints == 0)
      }
    }

    test("isOutsideDialog ignores dialog padding, border clicks, and zero-detail keyboard clicks") {
      val box = DashPage.DialogBox(left = 100d, right = 500d, top = 80d, bottom = 480d)

      // Clicks on the 24px padding inside the dialog rect do not close the sheet
      assert(!DashPage.isOutsideDialog(1d, 110d, 90d, box))
      assert(!DashPage.isOutsideDialog(1d, 490d, 470d, box))
      // Border coordinates are not outside
      assert(!DashPage.isOutsideDialog(1d, 100d, 80d, box))
      // Keyboard / synthetic zero-detail click (often at 0,0) is ignored
      assert(!DashPage.isOutsideDialog(0d, 0d, 0d, box))
      // Pointer clicks strictly outside on all four sides close the sheet
      assert(DashPage.isOutsideDialog(1d, 99d, 200d, box))
      assert(DashPage.isOutsideDialog(1d, 501d, 200d, box))
      assert(DashPage.isOutsideDialog(1d, 200d, 79d, box))
      assert(DashPage.isOutsideDialog(1d, 200d, 481d, box))
    }

    test("stale ABA failure reply is dropped and does not mark current selection failed") {
      val hall = room("hall")
      val rooms = Vector(hall)
      val req1 = Promise[Either[LoadFailure, Vector[Point]]]()
      val req2 = Promise[Either[LoadFailure, Vector[Point]]]()
      val req3 = Promise[Either[LoadFailure, Vector[Point]]]()
      var calls = 0

      val tracker = DashPage.SheetTracker(
        DashSelection(None, Gauge.Temperature, Window.Day),
        () => (),
        history = Some { (_, _, _, _) =>
          calls += 1
          calls match
            case 1 => req1.future
            case 2 => req2.future
            case _ => req3.future
        },
        clock = () => Now,
      )

      val selA = DashSelection(Some(hall.id), Gauge.Temperature, Window.Day)
      val selB = DashSelection(Some(hall.id), Gauge.Humidity, Window.Day)

      tracker.select(selA, rooms)
      tracker.select(selB, rooms)
      tracker.select(selA, rooms)

      req1.success(Left(LoadFailure(Some(500))))
      flushMicrotasks()
        .flatMap { _ =>
          assert(tracker.snapshot.status == LoadStatus.Loading)
          req3.success(Right(Vector(Point(Now, 21.5))))
          flushMicrotasks()
        }
        .map { _ =>
          assert(tracker.snapshot.status == LoadStatus.Ready)
          assert(tracker.snapshot.points == Vector(Point(Now, 21.5)))
        }
    }

    test("re-selecting the same room retries only when failed and is a no-op when ready") {
      val hall = room("hall")
      val rooms = Vector(hall)
      val sel = DashSelection(Some(hall.id), Gauge.Temperature, Window.Day)
      var calls = 0

      val tracker = DashPage.SheetTracker(
        DashSelection(None, Gauge.Temperature, Window.Day),
        () => (),
        history = Some { (_, _, _, _) =>
          calls += 1
          if calls == 1 then Future.successful(Left(LoadFailure(Some(503))))
          else Future.successful(Right(Vector(Point(Now, 22d))))
        },
        clock = () => Now,
      )

      assert(tracker.select(sel, rooms) == DashPage.SelectOutcome(selectionChanged = true, stateChanged = true))
      flushMicrotasks()
        .flatMap { _ =>
          assert(tracker.snapshot.status == LoadStatus.Failed(LoadFailure(Some(503))))
          // Same selection when room is absent cannot retry
          assert(
            tracker.select(sel, Vector.empty) == DashPage.SelectOutcome(selectionChanged = false, stateChanged = false)
          )
          // Same selection when failed and room is present retries
          assert(tracker.select(sel, rooms) == DashPage.SelectOutcome(selectionChanged = false, stateChanged = true))
          flushMicrotasks()
        }
        .map { _ =>
          assert(calls == 2)
          assert(tracker.snapshot.status == LoadStatus.Ready)
          // Same selection when ready is a no-op
          assert(tracker.select(sel, rooms) == DashPage.SelectOutcome(selectionChanged = false, stateChanged = false))
          assert(calls == 2)
        }
    }
  }
