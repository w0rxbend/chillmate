package com.worxbend.chillmate.platform.panel

import PanelTestSupport.*
import org.scalajs.dom
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.scalajs.concurrent.JSExecutionContext
import scala.scalajs.js
import utest.*

object DashPageTest extends TestSuite:
  private given ExecutionContext = JSExecutionContext.queue

  val tests: Tests = Tests {
    test("initial hash selection triggers history load only when the selected room first appears in feed") {
      val hall = room("hall")
      var historyCalls = 0
      var repaints = 0
      val initial = DashSelection(Some(hall.id), Gauge.Temperature, Window.Day)

      val tracker = SheetTracker(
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

      val tracker = SheetTracker(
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
      val _ = tracker.select(selA, rooms)
      val _ = tracker.select(selB, rooms)
      val _ = tracker.select(selA, rooms)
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

      val tracker = SheetTracker(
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
      val _ = tracker.select(DashSelection(Some(hall.id), Gauge.Temperature, Window.Day), rooms)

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

      val tracker = SheetTracker(
        DashSelection(None, Gauge.Temperature, Window.Day),
        () => repaints += 1,
        history = Some((_, _, _, _) => pending.future),
        clock = () => Now,
      )

      val _ = tracker.select(DashSelection(Some(hall.id), Gauge.Temperature, Window.Day), rooms)
      val _ = tracker.select(DashSelection(None, Gauge.Temperature, Window.Day), rooms)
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

      val tracker = SheetTracker(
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

      val _ = tracker.select(selA, rooms)
      val _ = tracker.select(selB, rooms)
      val _ = tracker.select(selA, rooms)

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

      val tracker = SheetTracker(
        DashSelection(None, Gauge.Temperature, Window.Day),
        () => (),
        history = Some { (_, _, _, _) =>
          calls += 1
          if calls == 1 then Future.successful(Left(LoadFailure(Some(503))))
          else Future.successful(Right(Vector(Point(Now, 22d))))
        },
        clock = () => Now,
      )

      assert(tracker.select(sel, rooms) == SelectOutcome.SelectionChanged)
      flushMicrotasks()
        .flatMap { _ =>
          assert(tracker.snapshot.status == LoadStatus.Failed(LoadFailure(Some(503))))
          // Same selection when room is absent cannot retry
          assert(tracker.select(sel, Vector.empty) == SelectOutcome.Unchanged)
          // Same selection when failed and room is present retries
          assert(tracker.select(sel, rooms) == SelectOutcome.Retried)
          flushMicrotasks()
        }
        .map { _ =>
          assert(calls == 2)
          assert(tracker.snapshot.status == LoadStatus.Ready)
          // Same selection when ready is a no-op
          assert(tracker.select(sel, rooms) == SelectOutcome.Unchanged)
          assert(calls == 2)
        }
    }

    test("failed Future from history settles SheetTracker to Failed(LoadFailure(None)) and honors requestId guard") {
      val hall = room("hall")
      val rooms = Vector(hall)
      val selA = DashSelection(Some(hall.id), Gauge.Temperature, Window.Day)
      val selB = DashSelection(Some(hall.id), Gauge.Humidity, Window.Day)
      val stalePromise = Promise[Either[LoadFailure, Vector[Point]]]()
      var calls = 0
      var repaints = 0

      val tracker = SheetTracker(
        DashSelection(None, Gauge.Temperature, Window.Day),
        () => repaints += 1,
        history = Some { (_, _, _, _) =>
          calls += 1
          calls match
            case 1 => Future.failed(new RuntimeException("history boom"))
            case 2 => stalePromise.future
            case _ => Future.successful(Right(Vector(Point(Now, 55d))))
        },
        clock = () => Now,
      )

      val _ = tracker.select(selA, rooms)
      flushMicrotasks()
        .flatMap { _ =>
          assert(tracker.snapshot.status == LoadStatus.Failed(LoadFailure(None)))
          assert(repaints == 1)
          // Retry on feed refresh, then switch selection before old failed Future resolves
          tracker.onFeed(FeedState(rooms, Map.empty, LoadStatus.Ready, Some(Now + 60000d), Now + 60000d))
          val _ = tracker.select(selB, rooms)
          flushMicrotasks()
        }
        .flatMap { _ =>
          assert(tracker.snapshot.status == LoadStatus.Ready)
          assert(tracker.snapshot.points == Vector(Point(Now, 55d)))
          stalePromise.failure(new RuntimeException("stale history boom"))
          flushMicrotasks()
        }
        .map { _ =>
          assert(tracker.snapshot.status == LoadStatus.Ready)
          assert(tracker.snapshot.points == Vector(Point(Now, 55d)))
        }
    }

    test("DashPage programmatic dialog close preserves hash and room selection for sync and async close events") {
      val hall = room("hall")
      val loft = room("loft")

      def runScenario(asyncClose: Boolean): Future[Unit] =
        val env = new FakePageEnv(initialHash = PanelHash.write(DashSelection(Some(hall.id), Gauge.Temperature, Window.Day)), asyncClose = asyncClose)
        var currentRooms = Vector(hall)
        var refreshFn: () => Unit = () => ()
        env.onSetInterval = (fn, idx) => if idx == 1 then refreshFn = fn
        env.withGlobals {
          val page = DashPage(
            env.shell,
            env.sheet,
            rooms = Some(() => Future.successful(Right(currentRooms))),
            history = Some((_, _, _, _) => Future.successful(Right(Vector(Point(Now, 21d))))),
            clock = () => Now,
          )
          page.start()
          flushMicrotasks()
            .flatMap { _ =>
              assert(env.dialog.open)
              val loftHash = PanelHash.write(DashSelection(Some(loft.id), Gauge.Temperature, Window.Day))
              env.hash = loftHash
              env.dispatchWindow("hashchange", js.Dynamic.literal())
              flushMicrotasks().map(_ => loftHash)
            }
            .flatMap { loftHash =>
              // Dialog closed because loft is not loaded yet, but URL hash was NOT clobbered
              assert(!env.dialog.open)
              assert(env.hash == loftHash)
              assert(env.replaceStateUrls.isEmpty)
              // Once loft appears on the next refresh, the dialog opens for loft
              currentRooms = Vector(hall, loft)
              refreshFn()
              flushMicrotasks()
            }
            .flatMap { _ =>
              assert(env.dialog.open)
              // User-initiated Escape/close clears room selection and updates URL hash
              env.dialog.close()
              flushMicrotasks()
            }
            .map { _ =>
              assert(!env.dialog.open)
              assert(env.replaceStateUrls.lastOption == Some(PanelHash.write(DashSelection(None, Gauge.Temperature, Window.Day))))
              page.stop()
            }
        }

      runScenario(asyncClose = false).flatMap(_ => runScenario(asyncClose = true))
    }

    test("DashPage.stop removes DOM listeners, clears intervals, resets started, and stops TvPage cleanly") {
      val hall = room("hall")
      val roomsPromise = Promise[Either[LoadFailure, Vector[Room]]]()
      val env = new FakePageEnv(initialHash = "", asyncClose = false)

      env.withGlobals {
        val page = DashPage(
          env.shell,
          env.sheet,
          rooms = Some(() => roomsPromise.future),
          history = Some((_, _, _, _) => Future.successful(Right(Vector.empty))),
          clock = () => Now,
        )
        // stop before start is a no-op
        page.stop()
        assert(env.clearedIntervals.isEmpty)

        page.start()
        assert(env.dialog.listenerCount("close") == 1)
        assert(env.dialog.listenerCount("cancel") == 1)
        assert(env.dialog.listenerCount("click") == 1)
        assert(env.windowListenerCount("hashchange") == 1)
        assert(env.registeredIntervals.length == 2)

        page.stop()
        assert(env.dialog.listenerCount("close") == 0)
        assert(env.dialog.listenerCount("cancel") == 0)
        assert(env.dialog.listenerCount("click") == 0)
        assert(env.windowListenerCount("hashchange") == 0)
        assert(env.clearedIntervals == Vector(1, 2))

        // Second stop is a no-op
        page.stop()
        assert(env.clearedIntervals == Vector(1, 2))

        // Late room reply after stop is ignored
        roomsPromise.success(Right(Vector(hall)))
        flushMicrotasks()
          .flatMap { _ =>
            assert(env.roomsEl.children.isEmpty)
            // Can start and stop again cleanly
            page.start()
            assert(env.dialog.listenerCount("close") == 1)
            assert(env.dialog.listenerCount("cancel") == 1)
            assert(env.dialog.listenerCount("click") == 1)
            assert(env.windowListenerCount("hashchange") == 1)
            page.stop()
            assert(env.dialog.listenerCount("close") == 0)
            assert(env.dialog.listenerCount("cancel") == 0)
            assert(env.dialog.listenerCount("click") == 0)
            assert(env.windowListenerCount("hashchange") == 0)

            // TvPage.stop clears intervals and drops late replies
            val tvPromise = Promise[Either[LoadFailure, Vector[Room]]]()
            val tv = TvPage(
              env.shell,
              rooms = Some(() => tvPromise.future),
              history = Some((_, _, _, _) => Future.successful(Right(Vector.empty))),
              clock = () => Now,
            )
            val beforeClear = env.clearedIntervals.length
            tv.start()
            tv.stop()
            assert(env.clearedIntervals.length == beforeClear + 2)
            tvPromise.success(Right(Vector(hall)))
            flushMicrotasks()
          }
          .map { _ =>
            assert(env.roomsEl.children.isEmpty)
          }
      }
    }

    test("SelectOutcome enum cases are exhaustive and SheetTracker works directly") {
      assert(
        SelectOutcome.values.toVector == Vector(
          SelectOutcome.Unchanged,
          SelectOutcome.Retried,
          SelectOutcome.SelectionChanged,
        )
      )

      val hall = room("hall")
      val tracker = SheetTracker(
        DashSelection(None, Gauge.Temperature, Window.Day),
        () => (),
        history = Some((_, _, _, _) => Future.successful(Right(Vector(Point(Now, 21d))))),
        clock = () => Now,
      )
      assert(
        tracker.select(
          DashSelection(Some(hall.id), Gauge.Temperature, Window.Day),
          Vector(hall),
        ) == SelectOutcome.SelectionChanged
      )
    }

    test("SheetTracker.stop drops in-flight replies and reset clears load state and lastFeedLoadedAt") {
      val hall = room("hall")
      val loft = room("loft")
      val pending1 = Promise[Either[LoadFailure, Vector[Point]]]()
      var calls = 0
      var repaints = 0

      val tracker = SheetTracker(
        DashSelection(None, Gauge.Temperature, Window.Day),
        () => repaints += 1,
        history = Some { (_, _, _, _) =>
          calls += 1
          if calls == 1 then pending1.future
          else Future.successful(Right(Vector(Point(Now, 23d))))
        },
        clock = () => Now,
      )

      val hallSel = DashSelection(Some(hall.id), Gauge.Temperature, Window.Day)
      val loftSel = DashSelection(Some(loft.id), Gauge.Humidity, Window.Week)
      tracker.onFeed(FeedState(Vector(hall, loft), Map.empty, LoadStatus.Ready, Some(Now), Now))
      val _ = tracker.select(hallSel, Vector(hall, loft))
      assert(calls == 1)

      tracker.stop()
      pending1.success(Right(Vector(Point(Now, 19d))))
      flushMicrotasks()
        .flatMap { _ =>
          assert(repaints == 0)
          assert(tracker.snapshot.status == LoadStatus.Loading)
          assert(tracker.snapshot.points.isEmpty)

          // Reset replaces selection, resets load state to Pending, and clears lastFeedLoadedAt
          tracker.reset(loftSel)
          assert(tracker.selection == loftSel)
          assert(tracker.snapshot.status == LoadStatus.Loading)

          // Same loadedAtMillis still triggers a fresh load after reset
          tracker.onFeed(FeedState(Vector(hall, loft), Map.empty, LoadStatus.Ready, Some(Now), Now))
          flushMicrotasks()
        }
        .map { _ =>
          assert(calls == 2)
          assert(repaints == 1)
          assert(tracker.snapshot.status == LoadStatus.Ready)
          assert(tracker.snapshot.points == Vector(Point(Now, 23d)))
        }
    }

    test("DashPage.stop closes open dialog without clobbering hash, drops late chart replies, and start resets from hash") {
      val hall = room("hall")
      val loft = room("loft")
      val hallHash = PanelHash.write(DashSelection(Some(hall.id), Gauge.Humidity, Window.Week))
      val loftHash = PanelHash.write(DashSelection(Some(loft.id), Gauge.Battery, Window.Hour))
      val inFlightHistory = Promise[Either[LoadFailure, Vector[Point]]]()
      var sheetRequests = Vector.empty[(RoomId, Gauge, Window)]

      val env = new FakePageEnv(initialHash = hallHash, asyncClose = true)
      env.withGlobals {
        val page = DashPage(
          env.shell,
          env.sheet,
          rooms = Some(() => Future.successful(Right(Vector(hall, loft)))),
          history = Some { (targetRoom, gauge, window, _) =>
            if gauge == Gauge.Temperature && window == Window.Day then
              Future.successful(Right(Vector(Point(Now, 21d))))
            else
              sheetRequests = sheetRequests :+ (targetRoom.id, gauge, window)
              if sheetRequests.length == 1 then inFlightHistory.future
              else Future.successful(Right(Vector(Point(Now, 88d))))
          },
          clock = () => Now,
        )

        page.start()
        flushMicrotasks()
          .flatMap { _ =>
            assert(env.dialog.open)
            assert(sheetRequests == Vector((hall.id, Gauge.Humidity, Window.Week)))

            // Stop closes the open dialog without changing the hash
            page.stop()
            val showModalsAtStop = env.dialog.showModalCalls
            val livePaintsAtStop = env.liveEl.replaceChildrenCalls
            val chartPaintsAtStop = env.chartEl.replaceChildrenCalls
            assert(!env.dialog.open)
            assert(env.hash == hallHash)
            assert(env.replaceStateUrls.isEmpty)

            // Late history reply resolving while stopped must not repaint or call showModal
            inFlightHistory.success(Right(Vector(Point(Now, 45d))))
            flushMicrotasks().map(_ => (showModalsAtStop, livePaintsAtStop, chartPaintsAtStop))
          }
          .flatMap { (showModalsAtStop, livePaintsAtStop, chartPaintsAtStop) =>
            assert(!env.dialog.open)
            assert(env.dialog.showModalCalls == showModalsAtStop)
            assert(env.liveEl.replaceChildrenCalls == livePaintsAtStop)
            assert(env.chartEl.replaceChildrenCalls == chartPaintsAtStop)
            assert(env.hash == hallHash)

            // Hash changes while stopped; restarting resets tracker to the new hash
            env.hash = loftHash
            page.start()
            flushMicrotasks()
          }
          .map { _ =>
            assert(env.dialog.open)
            assert(env.hash == loftHash)
            assert(env.replaceStateUrls.isEmpty)
            assert(
              sheetRequests == Vector(
                (hall.id, Gauge.Humidity, Window.Week),
                (loft.id, Gauge.Battery, Window.Hour),
              )
            )
            page.stop()
          }
      }
    }

    test("DashPage user close button and backdrop click close synchronously so microtasks cannot reopen dialog") {
      val hall = room("hall")
      val hallHash = PanelHash.write(DashSelection(Some(hall.id), Gauge.Temperature, Window.Day))
      val closedHash = PanelHash.write(DashSelection(None, Gauge.Temperature, Window.Day))

      def runCloseTrigger(trigger: FakePageEnv => Unit): Future[Unit] =
        val env = new FakePageEnv(initialHash = hallHash, asyncClose = true)
        var refreshFn: () => Unit = () => ()
        env.onSetInterval = (fn, idx) => if idx == 1 then refreshFn = fn
        env.withGlobals {
          val page = DashPage(
            env.shell,
            env.sheet,
            rooms = Some(() => Future.successful(Right(Vector(hall)))),
            history = Some((_, _, _, _) => Future.successful(Right(Vector(Point(Now, 21d))))),
            clock = () => Now,
          )
          page.start()
          flushMicrotasks()
            .flatMap { _ =>
              assert(env.dialog.open)
              val showModalsBeforeClose = env.dialog.showModalCalls
              // Trigger user close (button or backdrop)
              trigger(env)
              // Selection, hash, and dialog are updated synchronously before the async 'close' macrotask
              assert(!env.dialog.open)
              assert(env.hash == closedHash)
              assert(env.replaceStateUrls.lastOption == Some(closedHash))

              // Trigger a refresh immediately in the same turn (microtask runs before setTimeout(0) 'close' macrotask)
              refreshFn()
              flushMicrotasks().map(_ => showModalsBeforeClose)
            }
            .map { showModalsBeforeClose =>
              assert(!env.dialog.open)
              assert(env.dialog.showModalCalls == showModalsBeforeClose)
              assert(env.hash == closedHash)
              page.stop()
            }
        }

      runCloseTrigger { env =>
        val closeButton = env.liveEl.findAll(_.attrs.get(Html.KeyAttribute).contains("close")).headOption
        assert(closeButton.isDefined)
        closeButton.foreach(_.dispatch("click", js.Dynamic.literal()))
      }.flatMap { _ =>
        runCloseTrigger { env =>
          env.dialog.dispatch(
            "click",
            js.Dynamic.literal(target = env.dialog, detail = 1d, clientX = 10d, clientY = 10d),
          )
        }
      }
    }

    test("DashPage stop and start with unchanged hash reloads rooms and chart cleanly") {
      val hall = room("hall", temperature = 21d)
      val hallUpdated = room("hall", temperature = 23.5)
      val hallHash = PanelHash.write(DashSelection(Some(hall.id), Gauge.Humidity, Window.Day))
      var roomCalls = 0
      var sheetHistoryCalls = 0

      val env = new FakePageEnv(initialHash = hallHash, asyncClose = true)
      env.withGlobals {
        val page = DashPage(
          env.shell,
          env.sheet,
          rooms = Some { () =>
            roomCalls += 1
            Future.successful(Right(Vector(if roomCalls == 1 then hall else hallUpdated)))
          },
          history = Some { (_, gauge, _, _) =>
            if gauge == Gauge.Humidity then
              sheetHistoryCalls += 1
              Future.successful(Right(Vector(Point(Now, 40d + sheetHistoryCalls))))
            else Future.successful(Right(Vector(Point(Now, 21d))))
          },
          clock = () => Now,
        )

        page.start()
        flushMicrotasks()
          .flatMap { _ =>
            assert(env.dialog.open)
            assert(roomCalls == 1)
            assert(sheetHistoryCalls == 1)
            page.stop()
            assert(!env.dialog.open)
            page.start()
            flushMicrotasks()
          }
          .map { _ =>
            assert(env.dialog.open)
            assert(roomCalls == 2)
            assert(sheetHistoryCalls == 2)
            assert(env.liveEl.allText.contains("23.5"))
            page.stop()
          }
      }
    }

    test("DashPage preserves paintedChart across live room refreshes until snapshot changes") {
      val hall1 = room("hall", temperature = 21d)
      val hall2 = room("hall", temperature = 22.5)
      var currentRooms = Vector(hall1)
      var refreshFn: () => Unit = () => ()
      var tickFn: () => Unit = () => ()
      val env = new FakePageEnv(
        initialHash = PanelHash.write(DashSelection(Some(hall1.id), Gauge.Temperature, Window.Day)),
        asyncClose = false,
      )
      env.onSetInterval = (fn, idx) =>
        if idx == 1 then refreshFn = fn
        else if idx == 2 then tickFn = fn

      env.withGlobals {
        val page = DashPage(
          env.shell,
          env.sheet,
          rooms = Some(() => Future.successful(Right(currentRooms))),
          history = Some((_, _, _, _) => Future.successful(Right(Vector(Point(Now, 21d))))),
          clock = () => Now,
        )
        page.start()
        flushMicrotasks()
          .flatMap { _ =>
            assert(env.dialog.open)
            val liveAfterOpen = env.liveEl.replaceChildrenCalls
            val chartAfterOpen = env.chartEl.replaceChildrenCalls

            // Live room refresh and clock tick repaint liveEl, not chartEl
            currentRooms = Vector(hall2)
            refreshFn()
            flushMicrotasks().map(_ => (liveAfterOpen, chartAfterOpen))
          }
          .flatMap { (liveAfterOpen, chartAfterOpen) =>
            tickFn()
            assert(env.liveEl.replaceChildrenCalls > liveAfterOpen)
            assert(env.chartEl.replaceChildrenCalls == chartAfterOpen)
            assert(env.liveEl.allText.contains("22.5"))

            // Changing gauge repaints chartEl
            val humSegment = env.chartEl.findAll(_.attrs.get(Html.KeyAttribute).contains("gauge:humidity")).head
            humSegment.dispatch("click")
            flushMicrotasks().map(_ => chartAfterOpen)
          }
          .map { chartAfterOpen =>
            assert(env.chartEl.replaceChildrenCalls > chartAfterOpen)
            page.stop()
          }
      }
    }

    test("DashPage handles card click, gauge/window segment clicks, and ignores interior or keyboard backdrop clicks") {
      val hall = room("hall", temperature = 21d)
      val loft = room("loft", temperature = 19d)
      var historyCalls = Vector.empty[(RoomId, Gauge, Window)]
      val env = new FakePageEnv(initialHash = "", asyncClose = false)

      env.withGlobals {
        val page = DashPage(
          env.shell,
          env.sheet,
          rooms = Some(() => Future.successful(Right(Vector(hall, loft)))),
          history = Some { (target, gauge, window, _) =>
            if !(gauge == Gauge.Temperature && window == Window.Day && historyCalls.isEmpty && !env.dialog.open) then
              historyCalls = historyCalls :+ (target.id, gauge, window)
            Future.successful(Right(Vector(Point(Now, 21d))))
          },
          clock = () => Now,
        )

        page.start()
        flushMicrotasks()
          .flatMap { _ =>
            assert(!env.dialog.open)
            val loftCard = env.roomsEl.findAll(_.attrs.get(Html.KeyAttribute).contains(s"room:${loft.id.value}")).head
            loftCard.dispatch("click")
            flushMicrotasks()
          }
          .flatMap { _ =>
            assert(env.dialog.open)
            assert(env.dialog.attrs.get("style") == Some("--accent: #e76624"))
            assert(env.hash == PanelHash.write(DashSelection(Some(loft.id), Gauge.Temperature, Window.Day)))

            // Switch gauge and window via segment buttons
            val humBtn = env.chartEl.findAll(_.attrs.get(Html.KeyAttribute).contains("gauge:humidity")).head
            humBtn.dispatch("click")
            flushMicrotasks()
          }
          .flatMap { _ =>
            assert(env.hash == PanelHash.write(DashSelection(Some(loft.id), Gauge.Humidity, Window.Day)))
            val weekBtn = env.chartEl.findAll(_.attrs.get(Html.KeyAttribute).contains("window:7d")).head
            weekBtn.dispatch("click")
            flushMicrotasks()
          }
          .flatMap { _ =>
            assert(env.hash == PanelHash.write(DashSelection(Some(loft.id), Gauge.Humidity, Window.Week)))
            assert(historyCalls.contains((loft.id, Gauge.Humidity, Window.Day)))
            assert(historyCalls.contains((loft.id, Gauge.Humidity, Window.Week)))

            // Interior click, child-target click, and keyboard zero-detail click must NOT close dialog
            env.dialog.dispatch(
              "click",
              js.Dynamic.literal(target = env.dialog, detail = 1d, clientX = 120d, clientY = 120d),
            )
            env.dialog.dispatch(
              "click",
              js.Dynamic.literal(target = env.liveEl, detail = 1d, clientX = 10d, clientY = 10d),
            )
            env.dialog.dispatch(
              "click",
              js.Dynamic.literal(target = env.dialog, detail = 0d, clientX = 0d, clientY = 0d),
            )
            assert(env.dialog.open)

            // Outside backdrop pointer click closes dialog and clears room from hash
            env.dialog.dispatch(
              "click",
              js.Dynamic.literal(target = env.dialog, detail = 1d, clientX = 50d, clientY = 50d),
            )
            flushMicrotasks()
          }
          .map { _ =>
            assert(!env.dialog.open)
            assert(env.hash == PanelHash.write(DashSelection(None, Gauge.Humidity, Window.Week)))
            page.stop()
          }
      }
    }

    test("DashPage restores dialogOpen when dialog.close throws so later user close still clears room") {
      val hall = room("hall")
      val loft = room("loft")
      val hallHash = PanelHash.write(DashSelection(Some(hall.id), Gauge.Temperature, Window.Day))
      val loftHash = PanelHash.write(DashSelection(Some(loft.id), Gauge.Temperature, Window.Day))
      val closedHash = PanelHash.write(DashSelection(None, Gauge.Temperature, Window.Day))
      val env = new FakePageEnv(initialHash = hallHash, asyncClose = false)

      env.withGlobals {
        val page = DashPage(
          env.shell,
          env.sheet,
          rooms = Some(() => Future.successful(Right(Vector(hall)))),
          history = Some((_, _, _, _) => Future.successful(Right(Vector(Point(Now, 21d))))),
          clock = () => Now,
        )
        page.start()
        flushMicrotasks()
          .flatMap { _ =>
            assert(env.dialog.open)
            env.dialog.failNextClose = Some(new RuntimeException("close boom"))
            env.hash = loftHash
            val thrown =
              try
                env.dispatchWindow("hashchange")
                None
              catch case err: RuntimeException => Some(err.getMessage)
            assert(thrown == Some("close boom"))
            assert(env.dialog.open)

            // Because dialogOpen was restored to sheet.dialog.open in catch, a subsequent user close clears selection and hash
            env.dialog.close()
            flushMicrotasks()
          }
          .map { _ =>
            assert(!env.dialog.open)
            assert(env.hash == closedHash)
            assert(env.replaceStateUrls.lastOption == Some(closedHash))
            page.stop()
          }
      }
    }

    test("DashPage.stop while open followed by same-turn and delayed start ignores stale async close") {
      val hall = room("hall")
      val hallHash = PanelHash.write(DashSelection(Some(hall.id), Gauge.Temperature, Window.Day))
      val closedHash = PanelHash.write(DashSelection(None, Gauge.Temperature, Window.Day))

      def runSameTurnStart(): Future[Unit] =
        val env = new FakePageEnv(initialHash = hallHash, asyncClose = true)
        val secondLoad = Promise[Either[LoadFailure, Vector[Room]]]()
        var roomCalls = 0
        env.withGlobals {
          val page = DashPage(
            env.shell,
            env.sheet,
            rooms = Some { () =>
              roomCalls += 1
              if roomCalls == 1 then Future.successful(Right(Vector(hall)))
              else secondLoad.future
            },
            history = Some((_, _, _, _) => Future.successful(Right(Vector(Point(Now, 21d))))),
            clock = () => Now,
          )
          page.start()
          flushMicrotasks()
            .flatMap { _ =>
              assert(env.dialog.open)
              // stop queues an async 'close' event; same-turn start re-registers onClose before it fires
              page.stop()
              assert(!env.dialog.open)
              page.start()
              // Stale async 'close' runs while dialogOpen is false and !dialog.open -> must NOT clear hash
              flushMicrotasks()
            }
            .flatMap { _ =>
              assert(!env.dialog.open)
              assert(env.hash == hallHash)
              assert(env.replaceStateUrls.isEmpty)

              secondLoad.success(Right(Vector(hall)))
              flushMicrotasks()
            }
            .flatMap { _ =>
              assert(env.dialog.open)
              assert(env.hash == hallHash)
              // Real user close now clears selection and hash
              env.dialog.close()
              flushMicrotasks()
            }
            .map { _ =>
              assert(!env.dialog.open)
              assert(env.hash == closedHash)
              assert(env.replaceStateUrls.lastOption == Some(closedHash))
              page.stop()
            }
        }

      def runDelayedStart(): Future[Unit] =
        val env = new FakePageEnv(initialHash = hallHash, asyncClose = true)
        env.withGlobals {
          val page = DashPage(
            env.shell,
            env.sheet,
            rooms = Some(() => Future.successful(Right(Vector(hall)))),
            history = Some((_, _, _, _) => Future.successful(Right(Vector(Point(Now, 21d))))),
            clock = () => Now,
          )
          page.start()
          flushMicrotasks()
            .flatMap { _ =>
              assert(env.dialog.open)
              page.stop()
              // Queued async 'close' fires while stopped (listener removed)
              flushMicrotasks()
            }
            .flatMap { _ =>
              assert(!env.dialog.open)
              assert(env.hash == hallHash)
              assert(env.replaceStateUrls.isEmpty)

              page.start()
              flushMicrotasks()
            }
            .flatMap { _ =>
              assert(env.dialog.open)
              // Subsequent user close works cleanly after delayed restart
              env.dialog.close()
              flushMicrotasks()
            }
            .map { _ =>
              assert(!env.dialog.open)
              assert(env.hash == closedHash)
              assert(env.replaceStateUrls.lastOption == Some(closedHash))
              page.stop()
            }
        }

      runSameTurnStart().flatMap(_ => runDelayedStart())
    }

    test("DashPage async close-then-reopen race keeps dialog open and preserves user close ownership") {
      val hall = room("hall")
      val loft = room("loft")
      val hallHash = PanelHash.write(DashSelection(Some(hall.id), Gauge.Temperature, Window.Day))
      val loftHash = PanelHash.write(DashSelection(Some(loft.id), Gauge.Temperature, Window.Day))
      val closedHash = PanelHash.write(DashSelection(None, Gauge.Temperature, Window.Day))
      val env = new FakePageEnv(initialHash = hallHash, asyncClose = true)

      env.withGlobals {
        val page = DashPage(
          env.shell,
          env.sheet,
          rooms = Some(() => Future.successful(Right(Vector(hall)))),
          history = Some((_, _, _, _) => Future.successful(Right(Vector(Point(Now, 21d))))),
          clock = () => Now,
        )
        page.start()
        flushMicrotasks()
          .flatMap { _ =>
            assert(env.dialog.open)
            // Switch hash to unloaded room -> closes dialog and queues async 'close'
            env.hash = loftHash
            env.dispatchWindow("hashchange")
            assert(!env.dialog.open)

            // Same turn, before async 'close' runs: reopen hall via room card click
            val hallCard = env.roomsEl.findAll(_.attrs.get(Html.KeyAttribute).contains(s"room:${hall.id.value}")).head
            hallCard.dispatch("click")
            assert(env.dialog.open)
            assert(env.hash == hallHash)

            // Queued stale 'close' now fires while dialog is open -> must be ignored
            flushMicrotasks()
          }
          .flatMap { _ =>
            assert(env.dialog.open)
            assert(env.hash == hallHash)
            assert(!env.replaceStateUrls.contains(closedHash))

            // Real subsequent native close still clears selection and hash
            env.dialog.close()
            flushMicrotasks()
          }
          .map { _ =>
            assert(!env.dialog.open)
            assert(env.hash == closedHash)
            assert(env.replaceStateUrls.lastOption == Some(closedHash))
            page.stop()
          }
      }
    }

    test("DashPage Escape cancel clears selection and hash synchronously before refresh or async close") {
      val hall = room("hall")
      val hallHash = PanelHash.write(DashSelection(Some(hall.id), Gauge.Temperature, Window.Day))
      val closedHash = PanelHash.write(DashSelection(None, Gauge.Temperature, Window.Day))
      val env = new FakePageEnv(initialHash = hallHash, asyncClose = true)
      var refreshFn: () => Unit = () => ()
      var tickFn: () => Unit = () => ()
      env.onSetInterval = (fn, idx) =>
        if idx == 1 then refreshFn = fn
        else if idx == 2 then tickFn = fn

      env.withGlobals {
        val page = DashPage(
          env.shell,
          env.sheet,
          rooms = Some(() => Future.successful(Right(Vector(hall)))),
          history = Some((_, _, _, _) => Future.successful(Right(Vector(Point(Now, 21d))))),
          clock = () => Now,
        )
        page.start()
        flushMicrotasks()
          .flatMap { _ =>
            assert(env.dialog.open)
            val showModalsBefore = env.dialog.showModalCalls
            var prevented = false
            env.dialog.dispatch("cancel", js.Dynamic.literal(preventDefault = () => prevented = true))

            assert(prevented)
            assert(!env.dialog.open)
            assert(env.hash == closedHash)
            assert(env.replaceStateUrls.lastOption == Some(closedHash))

            // Immediate refresh and tick before async 'close' macrotask must not snap dialog back open
            refreshFn()
            tickFn()
            flushMicrotasks().map(_ => showModalsBefore)
          }
          .map { showModalsBefore =>
            assert(!env.dialog.open)
            assert(env.dialog.showModalCalls == showModalsBefore)
            assert(env.hash == closedHash)
            page.stop()
          }
      }
    }

    test("DashPage ignores clicks on still-mounted room and sheet buttons after stop") {
      val hall = room("hall")
      val loft = room("loft")
      val hallHash = PanelHash.write(DashSelection(Some(hall.id), Gauge.Temperature, Window.Day))
      var historyCalls = 0
      val env = new FakePageEnv(initialHash = hallHash, asyncClose = false)

      env.withGlobals {
        val page = DashPage(
          env.shell,
          env.sheet,
          rooms = Some(() => Future.successful(Right(Vector(hall, loft)))),
          history = Some { (_, _, _, _) =>
            historyCalls += 1
            Future.successful(Right(Vector(Point(Now, 21d))))
          },
          clock = () => Now,
        )
        page.start()
        flushMicrotasks()
          .flatMap { _ =>
            assert(env.dialog.open)
            val loftCard = env.roomsEl.findAll(_.attrs.get(Html.KeyAttribute).contains(s"room:${loft.id.value}")).head
            val closeBtn = env.liveEl.findAll(_.attrs.get(Html.KeyAttribute).contains("close")).head
            val humBtn = env.chartEl.findAll(_.attrs.get(Html.KeyAttribute).contains("gauge:humidity")).head
            val weekBtn = env.chartEl.findAll(_.attrs.get(Html.KeyAttribute).contains("window:7d")).head

            page.stop()
            val historyAfterStop = historyCalls
            val showModalsAfterStop = env.dialog.showModalCalls
            val liveAfterStop = env.liveEl.replaceChildrenCalls
            val chartAfterStop = env.chartEl.replaceChildrenCalls

            loftCard.dispatch("click")
            humBtn.dispatch("click")
            weekBtn.dispatch("click")
            closeBtn.dispatch("click")

            flushMicrotasks().map(_ => (historyAfterStop, showModalsAfterStop, liveAfterStop, chartAfterStop))
          }
          .map { (historyAfterStop, showModalsAfterStop, liveAfterStop, chartAfterStop) =>
            assert(historyCalls == historyAfterStop)
            assert(env.replaceStateUrls.isEmpty)
            assert(env.hash == hallHash)
            assert(!env.dialog.open)
            assert(env.dialog.showModalCalls == showModalsAfterStop)
            assert(env.liveEl.replaceChildrenCalls == liveAfterStop)
            assert(env.chartEl.replaceChildrenCalls == chartAfterStop)
          }
      }
    }

    test("DashPage.start rolls back listeners, timers, and state on partial failure and suppresses cleanup errors") {
      val hall = room("hall")
      val startupErr = new RuntimeException("startup boom")
      val cleanupErr = new RuntimeException("cleanup boom")
      var shouldFail = true
      val env = new FakePageEnv(initialHash = "", asyncClose = false)
      env.onSetInterval = (_, idx) => if shouldFail && idx == 2 then throw startupErr

      env.withGlobals {
        val page = DashPage(
          env.shell,
          env.sheet,
          rooms = Some(() => Future.successful(Right(Vector(hall)))),
          history = Some((_, _, _, _) => Future.successful(Right(Vector(Point(Now, 21d))))),
          clock = () => Now,
        )

        // Force cleanup dialog.close() to throw too so rollback must suppress NonFatal cleanup errors
        env.dialog.open = true
        env.dialog.failNextClose = Some(cleanupErr)

        val caught =
          try
            page.start()
            None
          catch case err: RuntimeException => Some(err)

        assert(caught.contains(startupErr))
        assert(caught.exists(_.getSuppressed.toVector == Vector(cleanupErr)))
        assert(env.dialog.listenerCount("close") == 0)
        assert(env.dialog.listenerCount("cancel") == 0)
        assert(env.dialog.listenerCount("click") == 0)
        assert(env.windowListenerCount("hashchange") == 0)
        assert(env.clearedIntervals == Vector(1))

        // Same exception instance thrown during rollback must not self-suppress
        val sharedErr = new RuntimeException("shared start cleanup boom")
        env.onSetInterval = (_, idx) => if shouldFail && idx == 4 then throw sharedErr
        env.dialog.open = true
        env.dialog.failNextClose = Some(sharedErr)

        val caughtShared =
          try
            page.start()
            None
          catch case err: RuntimeException => Some(err)

        assert(caughtShared.contains(sharedErr))
        assert(caughtShared.exists(_.getSuppressed.isEmpty))
        assert(env.dialog.listenerCount("close") == 0)
        assert(env.dialog.listenerCount("cancel") == 0)
        assert(env.dialog.listenerCount("click") == 0)
        assert(env.windowListenerCount("hashchange") == 0)
        assert(env.clearedIntervals == Vector(1, 3))

        // After rollback to Stopped, a subsequent start succeeds cleanly
        env.dialog.open = false
        shouldFail = false
        page.start()
        flushMicrotasks().map { _ =>
          assert(env.dialog.listenerCount("close") == 1)
          assert(env.dialog.listenerCount("cancel") == 1)
          assert(env.roomsEl.children.length == 1)
          page.stop()
        }
      }
    }

    test("DashPage.start is idempotent when already running") {
      val hall = room("hall")
      var roomCalls = 0
      val env = new FakePageEnv(initialHash = "", asyncClose = false)

      env.withGlobals {
        val page = DashPage(
          env.shell,
          env.sheet,
          rooms = Some { () =>
            roomCalls += 1
            Future.successful(Right(Vector(hall)))
          },
          history = Some((_, _, _, _) => Future.successful(Right(Vector(Point(Now, 21d))))),
          clock = () => Now,
        )

        page.start()
        page.start()
        flushMicrotasks().map { _ =>
          assert(roomCalls == 1)
          assert(env.dialog.listenerCount("close") == 1)
          assert(env.dialog.listenerCount("cancel") == 1)
          assert(env.dialog.listenerCount("click") == 1)
          assert(env.windowListenerCount("hashchange") == 1)
          assert(env.registeredIntervals == Vector(1, 2))
          page.stop()
        }
      }
    }

    test("DashPage onHashChange retries failed chart on Retried and is a no-op on Unchanged") {
      val hall = room("hall")
      val hallHash = PanelHash.write(DashSelection(Some(hall.id), Gauge.Humidity, Window.Day))
      var humidityCalls = 0
      val env = new FakePageEnv(initialHash = hallHash, asyncClose = false)

      env.withGlobals {
        val page = DashPage(
          env.shell,
          env.sheet,
          rooms = Some(() => Future.successful(Right(Vector(hall)))),
          history = Some { (_, gauge, _, _) =>
            if gauge == Gauge.Humidity then
              humidityCalls += 1
              if humidityCalls == 1 then Future.successful(Left(LoadFailure(Some(502))))
              else Future.successful(Right(Vector(Point(Now, 48d))))
            else Future.successful(Right(Vector(Point(Now, 21d))))
          },
          clock = () => Now,
        )

        page.start()
        flushMicrotasks()
          .flatMap { _ =>
            assert(humidityCalls == 1)
            assert(env.chartEl.allText.contains("HTTP 502"))
            val roomsBeforeRetry = env.roomsEl.replaceChildrenCalls

            // Same hash while failed -> SelectOutcome.Retried
            env.dispatchWindow("hashchange")
            assert(env.roomsEl.replaceChildrenCalls == roomsBeforeRetry)
            flushMicrotasks().map(_ => roomsBeforeRetry)
          }
          .flatMap { roomsBeforeRetry =>
            assert(humidityCalls == 2)
            assert(!env.chartEl.allText.contains("HTTP 502"))
            assert(env.roomsEl.replaceChildrenCalls == roomsBeforeRetry)
            assert(env.replaceStateUrls.isEmpty)

            val liveBeforeUnchanged = env.liveEl.replaceChildrenCalls
            val chartBeforeUnchanged = env.chartEl.replaceChildrenCalls

            // Same hash while ready -> SelectOutcome.Unchanged
            env.dispatchWindow("hashchange")
            flushMicrotasks().map(_ => (roomsBeforeRetry, liveBeforeUnchanged, chartBeforeUnchanged))
          }
          .map { (roomsBeforeRetry, liveBeforeUnchanged, chartBeforeUnchanged) =>
            assert(humidityCalls == 2)
            assert(env.roomsEl.replaceChildrenCalls == roomsBeforeRetry)
            assert(env.liveEl.replaceChildrenCalls == liveBeforeUnchanged)
            assert(env.chartEl.replaceChildrenCalls == chartBeforeUnchanged)
            page.stop()
          }
      }
    }

    test("DashPage sheet-only interactions do not rebuild rooms or summary slots") {
      val hall = room("hall", temperature = 21d)
      val loft = room("loft", temperature = 19d)
      var refreshFn: () => Unit = () => ()
      val env = new FakePageEnv(initialHash = "", asyncClose = false)
      env.onSetInterval = (fn, idx) => if idx == 1 then refreshFn = fn

      env.withGlobals {
        val page = DashPage(
          env.shell,
          env.sheet,
          rooms = Some(() => Future.successful(Right(Vector(hall, loft)))),
          history = Some((_, _, _, _) => Future.successful(Right(Vector(Point(Now, 21d))))),
          clock = () => Now,
        )

        page.start()
        flushMicrotasks()
          .flatMap { _ =>
            val roomsAfterLoad = env.roomsEl.replaceChildrenCalls
            val summaryAfterLoad = env.summaryEl.replaceChildrenCalls

            val hallCard = env.roomsEl.findAll(_.attrs.get(Html.KeyAttribute).contains(s"room:${hall.id.value}")).head
            hallCard.dispatch("click")
            flushMicrotasks().map(_ => (roomsAfterLoad, summaryAfterLoad))
          }
          .flatMap { (roomsAfterLoad, summaryAfterLoad) =>
            assert(env.dialog.open)
            assert(env.roomsEl.replaceChildrenCalls == roomsAfterLoad)
            assert(env.summaryEl.replaceChildrenCalls == summaryAfterLoad)

            val humBtn = env.chartEl.findAll(_.attrs.get(Html.KeyAttribute).contains("gauge:humidity")).head
            humBtn.dispatch("click")
            flushMicrotasks().map(_ => (roomsAfterLoad, summaryAfterLoad))
          }
          .flatMap { (roomsAfterLoad, summaryAfterLoad) =>
            val weekBtn = env.chartEl.findAll(_.attrs.get(Html.KeyAttribute).contains("window:7d")).head
            weekBtn.dispatch("click")
            flushMicrotasks().map(_ => (roomsAfterLoad, summaryAfterLoad))
          }
          .flatMap { (roomsAfterLoad, summaryAfterLoad) =>
            env.hash = PanelHash.write(DashSelection(Some(loft.id), Gauge.Humidity, Window.Week))
            env.dispatchWindow("hashchange")
            flushMicrotasks().map(_ => (roomsAfterLoad, summaryAfterLoad))
          }
          .flatMap { (roomsAfterLoad, summaryAfterLoad) =>
            val closeBtn = env.liveEl.findAll(_.attrs.get(Html.KeyAttribute).contains("close")).head
            closeBtn.dispatch("click")
            flushMicrotasks().map(_ => (roomsAfterLoad, summaryAfterLoad))
          }
          .flatMap { (roomsAfterLoad, summaryAfterLoad) =>
            assert(!env.dialog.open)
            assert(env.roomsEl.replaceChildrenCalls == roomsAfterLoad)
            assert(env.summaryEl.replaceChildrenCalls == summaryAfterLoad)

            // Feed refresh still performs a full repaint of rooms and summary
            refreshFn()
            flushMicrotasks().map(_ => (roomsAfterLoad, summaryAfterLoad))
          }
          .map { (roomsAfterLoad, summaryAfterLoad) =>
            assert(env.roomsEl.replaceChildrenCalls > roomsAfterLoad)
            assert(env.summaryEl.replaceChildrenCalls > summaryAfterLoad)
            page.stop()
          }
      }
    }

    test("DashPage uses injected clock for clockEl, dayEl, and tickFn Live -> Late -> Silent freshness transitions") {
      val t0 = new js.Date(2026, 11, 4, 9, 5, 0, 0).getTime()
      var nowMillis = t0
      val hall = roomWithReadings(
        "hall",
        Vector(Reading(Gauge.Temperature, 21.5, t0), Reading(Gauge.Age, 5d, t0)),
      )
      val hallHash = PanelHash.write(DashSelection(Some(hall.id), Gauge.Temperature, Window.Day))
      var tickFn: () => Unit = () => ()
      val env = new FakePageEnv(initialHash = hallHash, asyncClose = false)
      env.onSetInterval = (fn, idx) => if idx == 2 then tickFn = fn

      env.withGlobals {
        val page = DashPage(
          env.shell,
          env.sheet,
          rooms = Some(() => Future.successful(Right(Vector(hall)))),
          history = Some((_, _, _, _) => Future.successful(Right(Vector(Point(t0, 21.5))))),
          clock = () => nowMillis,
        )

        page.start()
        flushMicrotasks().map { _ =>
          assert(env.clockEl.textContent == "09:05")
          assert(env.dayEl.textContent == "Friday 4 December")
          assert(env.roomsEl.children(0).classList.contains("live"))
          assert(env.liveEl.allText.contains("Live"))

          nowMillis = t0 + 10d * 60d * 1000d
          tickFn()
          assert(env.clockEl.textContent == "09:15")
          assert(env.dayEl.textContent == "Friday 4 December")
          assert(env.roomsEl.children(0).classList.contains("late"))
          assert(env.liveEl.allText.contains("10 min ago"))

          nowMillis = t0 + 35d * 60d * 1000d
          tickFn()
          assert(env.clockEl.textContent == "09:40")
          assert(env.dayEl.textContent == "Friday 4 December")
          assert(env.roomsEl.children(0).classList.contains("silent"))
          assert(env.liveEl.allText.contains("No signal"))

          page.stop()
        }
      }
    }

    test("synchronous NonFatal throw from history or PanelClock settles SheetTracker to Failed and allows retry") {
      val hall = room("hall")
      val rooms = Vector(hall)
      val sel = DashSelection(Some(hall.id), Gauge.Temperature, Window.Day)
      var calls = 0
      var repaints = 0
      var currentClock = Now

      val tracker = SheetTracker(
        DashSelection(None, Gauge.Temperature, Window.Day),
        () => repaints += 1,
        history = Some { (targetRoom, gauge, window, now) =>
          calls += 1
          calls match
            case 1 => throw new RuntimeException("sync history boom")
            case 2 => HomeLoad.historyWith(targetRoom, gauge, window, now)(_ => Future.successful(Right(Vector.empty)))
            case _ => Future.successful(Right(Vector(Point(Now, 22.5))))
        },
        clock = () => currentClock,
      )

      tracker.onFeed(FeedState(rooms, Map.empty, LoadStatus.Ready, Some(Now), Now))
      assert(tracker.select(sel, rooms) == SelectOutcome.SelectionChanged)

      flushMicrotasks()
        .flatMap { _ =>
          // Sync throw from history settled to Failed instead of wedging in ChartLoad.InFlight
          assert(tracker.snapshot.status == LoadStatus.Failed(LoadFailure(None)))
          assert(repaints == 1)

          // Retry via re-selection when clock produces NaN -> PanelClock.bounds throws RangeError synchronously
          currentClock = Double.NaN
          assert(tracker.select(sel, rooms) == SelectOutcome.Retried)
          flushMicrotasks()
        }
        .flatMap { _ =>
          assert(calls == 2)
          assert(tracker.snapshot.status == LoadStatus.Failed(LoadFailure(None)))
          assert(repaints == 2)

          // Retry on next feed refresh recovers cleanly to Ready
          currentClock = Now + 60000d
          tracker.onFeed(FeedState(rooms, Map.empty, LoadStatus.Ready, Some(currentClock), currentClock))
          flushMicrotasks()
        }
        .map { _ =>
          assert(calls == 3)
          assert(repaints == 3)
          assert(tracker.snapshot.status == LoadStatus.Ready)
          assert(tracker.snapshot.points == Vector(Point(Now, 22.5)))
        }
    }

    test("DashPage.start settles synchronous NonFatal rooms throw cleanly without rolling back") {
      val hall = room("hall", temperature = 21.5)
      var calls = 0
      var refreshFn: () => Unit = () => ()
      val env = new FakePageEnv(initialHash = "", asyncClose = false)
      env.onSetInterval = (fn, idx) => if idx == 1 then refreshFn = fn

      env.withGlobals {
        val page = DashPage(
          env.shell,
          env.sheet,
          rooms = Some { () =>
            calls += 1
            if calls == 1 then throw new RuntimeException("sync rooms boom")
            else Future.successful(Right(Vector(hall)))
          },
          history = Some((_, _, _, _) => Future.successful(Right(Vector(Point(Now, 21.5))))),
          clock = () => Now,
        )

        page.start()
        assert(env.dialog.listenerCount("close") == 1)
        assert(env.registeredIntervals == Vector(1, 2))
        assert(env.clearedIntervals.isEmpty)

        flushMicrotasks()
          .flatMap { _ =>
            assert(env.statusEl.allText.contains("The rooms did not load."))
            assert(env.roomsEl.children.isEmpty)
            refreshFn()
            flushMicrotasks()
          }
          .map { _ =>
            assert(env.statusEl.allText.isEmpty)
            assert(env.roomsEl.children.length == 1)
            page.stop()
            assert(env.clearedIntervals == Vector(1, 2))
          }
      }
    }

    test("DashPage defers reading location.hash until start") {
      val hall = room("hall")
      val hallHash = PanelHash.write(DashSelection(Some(hall.id), Gauge.Humidity, Window.Week))
      val env = new FakePageEnv(initialHash = hallHash, asyncClose = false)

      // Construct outside env.withGlobals when global window is absent
      val page = DashPage(
        env.shell,
        env.sheet,
        rooms = Some(() => Future.successful(Right(Vector(hall)))),
        history = Some((_, _, _, _) => Future.successful(Right(Vector(Point(Now, 48d))))),
        clock = () => Now,
      )

      env.withGlobals {
        page.start()
        flushMicrotasks().map { _ =>
          assert(env.dialog.open)
          assert(env.hash == hallHash)
          page.stop()
        }
      }
    }

    test("DashPage.stop still closes an open dialog when feed.stop clearInterval throws") {
      val hall = room("hall")
      val hallHash = PanelHash.write(DashSelection(Some(hall.id), Gauge.Temperature, Window.Day))
      val clearErr = new RuntimeException("clearInterval boom")
      val env = new FakePageEnv(initialHash = hallHash, asyncClose = false)

      env.withGlobals {
        val page = DashPage(
          env.shell,
          env.sheet,
          rooms = Some(() => Future.successful(Right(Vector(hall)))),
          history = Some((_, _, _, _) => Future.successful(Right(Vector(Point(Now, 21d))))),
          clock = () => Now,
        )
        page.start()
        flushMicrotasks().map { _ =>
          assert(env.dialog.open)
          js.Dynamic.global.window.clearInterval = (id: Int) => {
            env.clearedIntervals = env.clearedIntervals :+ id
            if id == 1 then throw clearErr
          }

          val caught =
            try
              page.stop()
              None
            catch case err: Throwable => Some(err)

          assert(caught.contains(clearErr))
          assert(clearErr.getSuppressed.isEmpty)
          assert(env.dialog.listenerCount("close") == 0)
          assert(env.dialog.listenerCount("cancel") == 0)
          assert(env.dialog.listenerCount("click") == 0)
          assert(env.windowListenerCount("hashchange") == 0)
          assert(env.clearedIntervals == Vector(1, 2))
          assert(!env.dialog.open)

          // Second stop is a no-op
          page.stop()
          assert(env.clearedIntervals == Vector(1, 2))
        }
      }
    }

    test("DashPage.stop isolates removeEventListener, tracker, feed, and dialog.close failures and suppresses distinct secondary errors") {
      val hall = room("hall")
      val hallHash = PanelHash.write(DashSelection(Some(hall.id), Gauge.Humidity, Window.Day))
      val inFlightHistory = Promise[Either[LoadFailure, Vector[Point]]]()
      val removeCloseErr = new RuntimeException("remove close listener boom")
      val removeHashErr = new RuntimeException("remove hashchange listener boom")
      val closeDialogErr = new RuntimeException("dialog close boom")

      final class FaultyDialog extends FakeDialog(asyncClose = false):
        var failRemoveClose: Boolean = false
        override def removeEventListener(eventType: String, listener: js.Function1[js.Any, Unit]): Unit =
          if failRemoveClose && eventType == "close" then throw removeCloseErr
          else super.removeEventListener(eventType, listener)

      val env = new FakePageEnv(initialHash = hallHash, asyncClose = false)
      val faultyDialog = new FaultyDialog()
      val customSheet = SheetSlots(
        faultyDialog.asInstanceOf[dom.html.Dialog],
        env.liveEl.asInstanceOf[dom.Element],
        env.chartEl.asInstanceOf[dom.Element],
      )

      env.withGlobals {
        val page = DashPage(
          env.shell,
          customSheet,
          rooms = Some(() => Future.successful(Right(Vector(hall)))),
          history = Some { (_, gauge, _, _) =>
            if gauge == Gauge.Humidity then inFlightHistory.future
            else Future.successful(Right(Vector(Point(Now, 21d))))
          },
          clock = () => Now,
        )
        page.start()
        flushMicrotasks()
          .flatMap { _ =>
            assert(faultyDialog.open)
            faultyDialog.failRemoveClose = true
            faultyDialog.failNextClose = Some(closeDialogErr)
            js.Dynamic.global.window.removeEventListener = (_: String, _: js.Function1[js.Any, Unit]) => {
              throw removeHashErr
            }
            js.Dynamic.global.window.clearInterval = (id: Int) => {
              env.clearedIntervals = env.clearedIntervals :+ id
              // Reuse primary instance to verify ne self-suppression guard
              if id == 1 then throw removeCloseErr
            }

            val caught =
              try
                page.stop()
                None
              catch case err: Throwable => Some(err)

            assert(caught.contains(removeCloseErr))
            assert(removeCloseErr.getSuppressed.toVector == Vector(removeHashErr, closeDialogErr))
            assert(faultyDialog.listenerCount("cancel") == 0)
            assert(faultyDialog.listenerCount("click") == 0)
            assert(env.clearedIntervals == Vector(1, 2))
            assert(faultyDialog.closeCalls == 1)

            // tracker.stop() also ran, so late history reply does not repaint
            val chartPaintsAfterStop = env.chartEl.replaceChildrenCalls
            inFlightHistory.success(Right(Vector(Point(Now, 55d))))
            flushMicrotasks().map(_ => chartPaintsAfterStop)
          }
          .map { chartPaintsAfterStop =>
            assert(env.chartEl.replaceChildrenCalls == chartPaintsAfterStop)
            // Already Stopped, so second stop is a no-op
            page.stop()
            assert(faultyDialog.closeCalls == 1)
          }
      }
    }
  }
