package com.worxbend.chillmate.platform.panel

import org.scalajs.dom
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
    val _ = js.timers.setTimeout(0)(done.success(()))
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

      val tracker = DashPage.SheetTracker(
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

    test("failed Future from history settles SheetTracker to Failed(LoadFailure(None)) and honors requestId guard") {
      val hall = room("hall")
      val rooms = Vector(hall)
      val selA = DashSelection(Some(hall.id), Gauge.Temperature, Window.Day)
      val selB = DashSelection(Some(hall.id), Gauge.Humidity, Window.Day)
      val stalePromise = Promise[Either[LoadFailure, Vector[Point]]]()
      var calls = 0
      var repaints = 0

      val tracker = DashPage.SheetTracker(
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
        )
        // stop before start is a no-op
        page.stop()
        assert(env.clearedIntervals.isEmpty)

        page.start()
        assert(env.dialog.listenerCount("close") == 1)
        assert(env.dialog.listenerCount("click") == 1)
        assert(env.windowListenerCount("hashchange") == 1)
        assert(env.registeredIntervals.length == 2)

        page.stop()
        assert(env.dialog.listenerCount("close") == 0)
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
            assert(env.dialog.listenerCount("click") == 1)
            assert(env.windowListenerCount("hashchange") == 1)
            page.stop()
            assert(env.dialog.listenerCount("close") == 0)
            assert(env.dialog.listenerCount("click") == 0)
            assert(env.windowListenerCount("hashchange") == 0)

            // TvPage.stop clears intervals and drops late replies
            val tvPromise = Promise[Either[LoadFailure, Vector[Room]]]()
            val tv = TvPage(
              env.shell,
              rooms = Some(() => tvPromise.future),
              history = Some((_, _, _, _) => Future.successful(Right(Vector.empty))),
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

    test("SelectOutcome enum cases expose expected flags and SheetTracker works directly") {
      assert(!SelectOutcome.Unchanged.selectionChanged && !SelectOutcome.Unchanged.stateChanged)
      assert(!SelectOutcome.Retried.selectionChanged && SelectOutcome.Retried.stateChanged)
      assert(SelectOutcome.SelectionChanged.selectionChanged && SelectOutcome.SelectionChanged.stateChanged)
      assert(DashPage.SelectOutcome(selectionChanged = false, stateChanged = false) == SelectOutcome.Unchanged)
      assert(DashPage.SelectOutcome(selectionChanged = false, stateChanged = true) == SelectOutcome.Retried)
      assert(DashPage.SelectOutcome(selectionChanged = true, stateChanged = true) == SelectOutcome.SelectionChanged)

      val hall = room("hall")
      val tracker = SheetTracker(
        DashSelection(None, Gauge.Temperature, Window.Day),
        () => (),
        history = Some((_, _, _, _) => Future.successful(Right(Vector(Point(Now, 21d))))),
        clock = () => Now,
      )
      assert(tracker.select(DashSelection(Some(hall.id), Gauge.Temperature, Window.Day), Vector(hall)) == SelectOutcome.SelectionChanged)
    }
  }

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
    var children: js.Array[FakeNode] = js.Array()
    val listeners = js.Dictionary.empty[js.Array[js.Function1[js.Any, Unit]]]
    val classList = new FakeClassList()
    var textContent: String = ""
    var id: String = ""
    var `type`: String = ""

    def setAttribute(name: String, value: String): Unit = attrs(name) = value
    def getAttribute(name: String): String = attrs.getOrElse(name, null)
    def contains(other: js.Any): Boolean = (other.asInstanceOf[AnyRef] eq this) || children.exists(_.contains(other))
    def appendChild(child: FakeNode): FakeNode =
      val _ = children.push(child)
      child
    def replaceChildren(next: FakeNode*): Unit = children = js.Array(next*)
    def querySelectorAll(@scala.annotation.unused selector: String): js.Dynamic =
      js.Dynamic.literal(length = 0, item = (_: Int) => null)
    def addEventListener(eventType: String, listener: js.Function1[js.Any, Unit]): Unit =
      val _ = listeners.getOrElseUpdate(eventType, js.Array()).push(listener)
    def removeEventListener(eventType: String, listener: js.Function1[js.Any, Unit]): Unit =
      listeners.get(eventType).foreach { arr =>
        val idx = arr.indexOf(listener)
        if idx >= 0 then
          val _ = arr.splice(idx, 1)
      }
    def listenerCount(eventType: String): Int = listeners.get(eventType).map(_.length).getOrElse(0)
    def dispatch(eventType: String, event: js.Any): Unit =
      listeners.get(eventType).foreach(_.toArray.foreach(fn => fn(event)))

  private class FakeDialog(asyncClose: Boolean) extends FakeNode("dialog"):
    var open: Boolean = false
    def showModal(): Unit = open = true
    def close(): Unit =
      if open then
        open = false
        if asyncClose then
          val _ = js.timers.setTimeout(0)(dispatch("close", js.Dynamic.literal()))
        else dispatch("close", js.Dynamic.literal())
    def getBoundingClientRect(): js.Dynamic =
      js.Dynamic.literal(left = 100d, right = 500d, top = 80d, bottom = 480d)

  private final class FakePageEnv(initialHash: String, asyncClose: Boolean):
    var hash: String = initialHash
    var replaceStateUrls: Vector[String] = Vector.empty
    var registeredIntervals: Vector[Int] = Vector.empty
    var clearedIntervals: Vector[Int] = Vector.empty
    var onSetInterval: (() => Unit, Int) => Unit = (_, _) => ()
    private val windowListeners = js.Dictionary.empty[js.Array[js.Function1[js.Any, Unit]]]
    private var nextIntervalId = 0

    val clockEl = new FakeNode("div")
    val dayEl = new FakeNode("div")
    val summaryEl = new FakeNode("div")
    val statusEl = new FakeNode("div")
    val roomsEl = new FakeNode("div")
    val dialog = new FakeDialog(asyncClose)
    val liveEl = new FakeNode("div")
    val chartEl = new FakeNode("div")

    val shell: PageShell = PageShell(
      clockEl.asInstanceOf[dom.Element],
      dayEl.asInstanceOf[dom.Element],
      summaryEl.asInstanceOf[dom.Element],
      statusEl.asInstanceOf[dom.Element],
      roomsEl.asInstanceOf[dom.Element],
    )
    val sheet: SheetSlots = SheetSlots(
      dialog.asInstanceOf[dom.html.Dialog],
      liveEl.asInstanceOf[dom.Element],
      chartEl.asInstanceOf[dom.Element],
    )

    def windowListenerCount(eventType: String): Int =
      windowListeners.get(eventType).map(_.length).getOrElse(0)

    def dispatchWindow(eventType: String, event: js.Any): Unit =
      windowListeners.get(eventType).foreach(_.toArray.foreach(fn => fn(event)))

    def withGlobals[A](body: => Future[A]): Future[A] =
      val globalThis = js.Dynamic.global.globalThis
      val prevDoc = globalThis.document
      val prevWin = globalThis.window
      val prevElement = globalThis.Element
      val prevHtmlElement = globalThis.HTMLElement
      val fakeCtor = js.constructorOf[FakeNode]
      val env = this
      val locationObj = js.Dynamic.literal()
      val _ = js.Object.defineProperty(
        locationObj.asInstanceOf[js.Object],
        "hash",
        new js.PropertyDescriptor {
          get = js.defined(() => env.hash)
          set = js.defined((v: Any) => env.hash = v.toString)
          configurable = true
        },
      )
      globalThis.Element = fakeCtor
      globalThis.HTMLElement = fakeCtor
      globalThis.document = js.Dynamic.literal(
        activeElement = new FakeNode("body"),
        createElement = (tag: String) => new FakeNode(tag),
        createElementNS = (_: String, tag: String) => new FakeNode(tag),
        createTextNode = (text: String) => {
          val n = new FakeNode("#text")
          n.textContent = text
          n
        },
      )
      globalThis.window = js.Dynamic.literal(
        location = locationObj,
        history = js.Dynamic.literal(
          replaceState = (_: js.Any, _: String, url: String) => {
            env.replaceStateUrls = env.replaceStateUrls :+ url
            env.hash = url
          }
        ),
        addEventListener = (eventType: String, listener: js.Function1[js.Any, Unit]) => {
          windowListeners.getOrElseUpdate(eventType, js.Array()).push(listener)
        },
        removeEventListener = (eventType: String, listener: js.Function1[js.Any, Unit]) => {
          windowListeners.get(eventType).foreach { arr =>
            val idx = arr.indexOf(listener)
            if idx >= 0 then
              val _ = arr.splice(idx, 1)
          }
        },
        setInterval = (fn: js.Function0[Unit], _: Double) => {
          nextIntervalId += 1
          registeredIntervals = registeredIntervals :+ nextIntervalId
          onSetInterval(() => fn(), nextIntervalId)
          nextIntervalId
        },
        clearInterval = (id: Int) => {
          clearedIntervals = clearedIntervals :+ id
        },
      )
      val result =
        try body
        catch
          case err: Throwable =>
            restore(globalThis, prevDoc, prevWin, prevElement, prevHtmlElement)
            throw err
      result.andThen { _ =>
        restore(globalThis, prevDoc, prevWin, prevElement, prevHtmlElement)
      }

    private def restore(
        globalThis: js.Dynamic,
        prevDoc: js.Dynamic,
        prevWin: js.Dynamic,
        prevElement: js.Dynamic,
        prevHtmlElement: js.Dynamic,
    ): Unit =
      globalThis.document = prevDoc
      globalThis.window = prevWin
      globalThis.Element = prevElement
      globalThis.HTMLElement = prevHtmlElement
