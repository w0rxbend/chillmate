package com.worxbend.chillmate.platform.dashglyphora

import com.worxbend.chillmate.platform.dash.DashFailure
import com.worxbend.chillmate.platform.dash.DashView
import com.worxbend.chillmate.platform.dash.GaugeReading
import com.worxbend.chillmate.platform.dash.HubCard
import com.worxbend.chillmate.platform.dash.HubName
import com.worxbend.chillmate.platform.dash.SensorCard

import io.worxbend.tui.core.Size
import io.worxbend.tui.testsupport.Pilot
import wvlet.uni.http.Http
import wvlet.uni.http.HttpClientConfig
import wvlet.uni.http.HttpSyncClient
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.test.UniTest

import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import scala.jdk.CollectionConverters.*

class GlyphDashTest extends UniTest:
  test("the screen shows the living-room gauge and r reloads") {
    val loads = new AtomicInteger
    val app = GlyphDash(() => GlyphDashTest.ready(loads.incrementAndGet()))
    Pilot.using(Size(80, 24))(backend => app.runWith(backend)) { pilot =>
      pilot.await("the gauge is drawn")(pilot.screenText.contains("hubs/hall-1"))
      assert(pilot.screenText.contains("chillmate"))
      assert(pilot.screenText.contains("living-room"))
      assert(pilot.screenText.contains("temperature C"))
      assert(pilot.screenText.contains("23.4"))
      val afterFirst = loads.get()
      pilot.pressKey("r")
      pilot.awaitIdle()
      pilot.await("the reload is drawn")(pilot.screenText.contains("hall-2"))
      assert(loads.get() > afterFirst)
      assert(pilot.screenText.contains("hubs/hall-2"))
      assert(!pilot.screenText.contains("hall-1"))
      pilot.pressKey("q")
      assert(pilot.awaitTermination())
    }
  }

  test("shows Loading state while the initial load blocks and transitions to Ready") {
    val release = new CountDownLatch(1)
    val released = new AtomicBoolean(false)
    val app = GlyphDash(() =>
      released.set(release.await(5, TimeUnit.SECONDS))
      GlyphDashTest.ready(1)
    )
    try
      Pilot.using(Size(80, 24))(backend => app.runWith(backend)) { pilot =>
        pilot.await("loading is drawn")(pilot.screenText.contains("reading hubs"))
        assert(pilot.screenText.contains("chillmate"))
        assert(pilot.screenText.contains("reading hubs"))
        release.countDown()
        pilot.await("ready state is drawn")(pilot.screenText.contains("hubs/hall-1"))
        assert(!pilot.screenText.contains("reading hubs"))
        pilot.pressKey("q")
        assert(pilot.awaitTermination())
      }
    finally release.countDown()
    assert(released.get())
  }

  test("shows Empty state when no hubs are stored") {
    val app = GlyphDash(() => DashView.Empty)
    Pilot.using(Size(80, 24))(backend => app.runWith(backend)) { pilot =>
      pilot.await("empty state is drawn")(pilot.screenText.contains("no hubs stored"))
      assert(pilot.screenText.contains("chillmate"))
      assert(pilot.screenText.contains("no hubs stored"))
      pilot.pressKey("q")
      assert(pilot.awaitTermination())
    }
  }

  test("transitions cleanly between Ready and Failed states across reloads") {
    val loads = new AtomicInteger
    val app = GlyphDash(() =>
      loads.incrementAndGet() match
        case 1 => GlyphDashTest.ready(1)
        case 2 => DashView.Failed(DashFailure.Unreachable)
        case n => GlyphDashTest.ready(n)
    )
    Pilot.using(Size(80, 24))(backend => app.runWith(backend)) { pilot =>
      pilot.await("initial ready is drawn")(pilot.screenText.contains("hubs/hall-1"))
      pilot.pressKey("r")
      pilot.await("failed state is drawn")(pilot.screenText.contains("The platform could not be reached."))
      assert(!pilot.screenText.contains("hubs/hall-1"))
      pilot.pressKey("r")
      pilot.await("recovered ready is drawn")(pilot.screenText.contains("hubs/hall-3"))
      assert(!pilot.screenText.contains("The platform could not be reached."))
      pilot.pressKey("q")
      assert(pilot.awaitTermination())
    }
  }

  test("a slower earlier load does not overwrite a newer reload") {
    val loads = new AtomicInteger
    val firstStarted = new CountDownLatch(1)
    val releaseFirst = new CountDownLatch(1)
    val firstFinished = new CountDownLatch(1)
    val firstReleased = new AtomicBoolean(false)
    val app = GlyphDash(() =>
      val current = loads.incrementAndGet()
      if current == 1 then
        firstStarted.countDown()
        firstReleased.set(releaseFirst.await(5, TimeUnit.SECONDS))
        try GlyphDashTest.ready(1)
        finally firstFinished.countDown()
      else GlyphDashTest.ready(current)
    )
    try
      Pilot.using(Size(80, 24))(backend => app.runWith(backend)) { pilot =>
        assert(firstStarted.await(5, TimeUnit.SECONDS))
        pilot.pressKey("r")
        pilot.await("the newer reload is drawn")(pilot.screenText.contains("hubs/hall-2"))
        releaseFirst.countDown()
        assert(firstFinished.await(5, TimeUnit.SECONDS))
        pilot.awaitIdle()
        assert(pilot.screenText.contains("hubs/hall-2"))
        assert(!pilot.screenText.contains("hubs/hall-1"))
        pilot.pressKey("q")
        assert(pilot.awaitTermination())
      }
    finally releaseFirst.countDown()
    assert(firstReleased.get())
  }

  test("a slower earlier defect does not overwrite a newer successful reload") {
    val loads = new AtomicInteger
    val firstStarted = new CountDownLatch(1)
    val releaseFirst = new CountDownLatch(1)
    val firstFinished = new CountDownLatch(1)
    val firstReleased = new AtomicBoolean(false)
    val app = GlyphDash(() =>
      val current = loads.incrementAndGet()
      if current == 1 then
        firstStarted.countDown()
        firstReleased.set(releaseFirst.await(5, TimeUnit.SECONDS))
        try throw IllegalStateException("stale failure")
        finally firstFinished.countDown()
      else GlyphDashTest.ready(current)
    )
    try
      Pilot.using(Size(80, 24))(backend => app.runWith(backend)) { pilot =>
        assert(firstStarted.await(5, TimeUnit.SECONDS))
        pilot.pressKey("r")
        pilot.await("the newer reload is drawn")(pilot.screenText.contains("hubs/hall-2"))
        releaseFirst.countDown()
        assert(firstFinished.await(5, TimeUnit.SECONDS))
        pilot.awaitIdle()
        assert(pilot.screenText.contains("hubs/hall-2"))
        assert(!pilot.screenText.contains("The dashboard failed with IllegalStateException."))
        pilot.pressKey("q")
        assert(pilot.awaitTermination())
      }
    finally releaseFirst.countDown()
    assert(firstReleased.get())
  }

  test("a failed read stays on the error line") {
    val app = GlyphDash(() => DashView.Failed(DashFailure.Unreachable))
    Pilot.using(Size(80, 24))(backend => app.runWith(backend)) { pilot =>
      pilot.await("the error is drawn")(pilot.screenText.contains("The platform could not be reached."))
      assert(pilot.screenText.contains("chillmate"))
      pilot.pressKey("q")
      assert(pilot.awaitTermination())
    }
  }

  test("a defect in the loader is not shown as an outage") {
    val app = GlyphDash(() => throw IllegalStateException("broken loader"))
    Pilot.using(Size(80, 24))(backend => app.runWith(backend)) { pilot =>
      pilot.await("the defect is drawn")(
        pilot.screenText.contains("The dashboard failed with IllegalStateException.")
      )
      assert(pilot.screenText.contains("chillmate"))
      pilot.pressKey("q")
      assert(pilot.awaitTermination())
    }
  }

  test("a defect recovers to Ready on reload") {
    val loads = new AtomicInteger
    val app = GlyphDash(() =>
      if loads.incrementAndGet() == 1 then throw IllegalStateException("transient loader failure")
      else GlyphDashTest.ready(2)
    )
    Pilot.using(Size(80, 24))(backend => app.runWith(backend)) { pilot =>
      pilot.await("the defect is drawn")(
        pilot.screenText.contains("The dashboard failed with IllegalStateException.")
      )
      pilot.pressKey("r")
      pilot.await("recovered ready is drawn")(pilot.screenText.contains("hubs/hall-2"))
      assert(!pilot.screenText.contains("The dashboard failed with IllegalStateException."))
      pilot.pressKey("q")
      assert(pilot.awaitTermination())
    }
  }

  test("renders Ready with hasMore notice and Problem and Status failures") {
    val loads = new AtomicInteger
    val app = GlyphDash(() =>
      loads.incrementAndGet() match
        case 1 => GlyphDashTest.ready(1, hasMore = true)
        case 2 => DashView.Failed(DashFailure.Problem("The resource does not exist."))
        case _ => DashView.Failed(DashFailure.Status(502))
    )
    Pilot.using(Size(80, 24))(backend => app.runWith(backend)) { pilot =>
      pilot.await("ready with more pages is drawn")(pilot.screenText.contains("more pages were not loaded"))
      assert(pilot.screenText.contains("hubs/hall-1"))
      pilot.pressKey("r")
      pilot.await("problem detail is drawn")(pilot.screenText.contains("The resource does not exist."))
      assert(!pilot.screenText.contains("more pages were not loaded"))
      pilot.pressKey("r")
      pilot.await("status failure is drawn")(pilot.screenText.contains("The platform returned HTTP 502."))
      assert(!pilot.screenText.contains("The resource does not exist."))
      pilot.pressKey("q")
      assert(pilot.awaitTermination())
    }
  }

  test("restarting the same GlyphDash resets Loading state and ignores stale pre-stop loads") {
    val loads = new AtomicInteger
    val releaseSecond = new CountDownLatch(1)
    val secondReleased = new AtomicBoolean(false)
    val app = GlyphDash(() =>
      loads.incrementAndGet() match
        case 1 => GlyphDashTest.ready(1)
        case n =>
          secondReleased.set(releaseSecond.await(5, TimeUnit.SECONDS))
          GlyphDashTest.ready(n)
    )

    Pilot.using(Size(80, 24))(backend => app.runWith(backend)) { pilot =>
      pilot.await("first run ready is drawn")(pilot.screenText.contains("hubs/hall-1"))
      pilot.pressKey("q")
      assert(pilot.awaitTermination())
    }

    try
      Pilot.using(Size(80, 24))(backend => app.runWith(backend)) { pilot =>
        pilot.await("restarted loading is drawn")(pilot.screenText.contains("reading hubs"))
        assert(!pilot.screenText.contains("hubs/hall-1"))
        releaseSecond.countDown()
        pilot.await("second run ready is drawn")(pilot.screenText.contains("hubs/hall-2"))
        assert(!pilot.screenText.contains("reading hubs"))
        pilot.pressKey("q")
        assert(pilot.awaitTermination())
      }
    finally releaseSecond.countDown()
    assert(secondReleased.get())

    val staleLoads = new AtomicInteger
    val firstStarted = new CountDownLatch(1)
    val releaseFirst = new CountDownLatch(1)
    val firstFinished = new CountDownLatch(1)
    val firstReleased = new AtomicBoolean(false)
    val restartedApp = GlyphDash(() =>
      val current = staleLoads.incrementAndGet()
      if current == 1 then
        firstStarted.countDown()
        try
          firstReleased.set(releaseFirst.await(5, TimeUnit.SECONDS))
          GlyphDashTest.ready(1)
        finally firstFinished.countDown()
      else GlyphDashTest.ready(current)
    )

    try
      Pilot.using(Size(80, 24))(backend => restartedApp.runWith(backend)) { pilot =>
        assert(firstStarted.await(5, TimeUnit.SECONDS))
        pilot.await("initial loading is drawn")(pilot.screenText.contains("reading hubs"))
        pilot.pressKey("q")
        assert(pilot.awaitTermination())
      }

      Pilot.using(Size(80, 24))(backend => restartedApp.runWith(backend)) { pilot =>
        pilot.await("restarted run ready is drawn")(pilot.screenText.contains("hubs/hall-2"))
        releaseFirst.countDown()
        assert(firstFinished.await(5, TimeUnit.SECONDS))
        pilot.awaitIdle()
        assert(pilot.screenText.contains("hubs/hall-2"))
        assert(!pilot.screenText.contains("hubs/hall-1"))
        pilot.pressKey("q")
        assert(pilot.awaitTermination())
      }
    finally releaseFirst.countDown()
    assert(firstFinished.await(5, TimeUnit.SECONDS))
    assert(firstReleased.get())
  }

  test("runForOrigin renders BadOrigin without opening HttpSyncClient") {
    val opened = new AtomicBoolean(false)
    GlyphDash.runForOrigin(
      "http://user:pass@127.0.0.1:8080",
      () => {
        opened.set(true)
        throw IllegalStateException("client should not be opened")
      }
    ) { app =>
      Pilot.using(Size(80, 24))(backend => app.runWith(backend)) { pilot =>
        pilot.await("bad origin is drawn")(
          pilot.screenText.contains("The platform origin must be an http URL.")
        )
        assert(!opened.get())
        pilot.pressKey("q")
        assert(pilot.awaitTermination())
      }
    }
  }

  test("quitting during an in-flight load stops cleanly and closes the TaskScope") {
    val started = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    val finished = new CountDownLatch(1)
    val app = GlyphDash(() =>
      started.countDown()
      try
        val _ = release.await(5, TimeUnit.SECONDS)
        GlyphDashTest.ready(1)
      finally finished.countDown()
    )
    try
      Pilot.using(Size(80, 24))(backend => app.runWith(backend)) { pilot =>
        assert(started.await(5, TimeUnit.SECONDS))
        pilot.await("loading is drawn")(pilot.screenText.contains("reading hubs"))
        pilot.pressKey("q")
        assert(pilot.awaitTermination())
      }
    finally release.countDown()
    assert(finished.await(5, TimeUnit.SECONDS))
  }

  test("an anonymous defect subclass renders its class name instead of blank") {
    val anonymous = new RuntimeException("anon loader") {}
    assert(anonymous.getClass.getSimpleName.isEmpty)
    val app = GlyphDash(() => throw anonymous)
    Pilot.using(Size(140, 24))(backend => app.runWith(backend)) { pilot =>
      pilot.await("the anonymous defect is drawn")(
        pilot.screenText.contains(s"The dashboard failed with ${anonymous.getClass.getName}.")
      )
      pilot.pressKey("q")
      assert(pilot.awaitTermination())
    }
  }

  test("runForOrigin normalizes trailing slashes, renders HTTP response, and closes HttpSyncClient on exit and error") {
    val seenUrls = new CopyOnWriteArrayList[String]()
    val closeCount = new AtomicInteger(0)
    val hubsJson = """{"hubs":[{"name":"hubs/hall","metrics_url":"http://192.168.1.20/metrics"}]}"""
    val sensorsJson =
      """{"sensors":[{"name":"hubs/hall/sensors/living-room","display_name":"living-room","mac":"A4:C1:38:02:83:F4","latest_samples":[""" +
        """{"name":"hubs/hall/sensors/living-room/samples/1","metric":"mijia_temperature_celsius","value":23.4,"observed_at":"2026-12-03T00:00:00Z","scrape":"hubs/hall/scrapes/1"}""" +
        """]}]}"""

    val stub = GlyphDashTest.stubClient(
      request => {
        val _ = seenUrls.add(request.uri)
        request.uri match
          case "http://127.0.0.1:8080/v1/hubs?page_size=100"              => Response.ok.withJsonContent(hubsJson)
          case "http://127.0.0.1:8080/v1/hubs/hall/sensors?page_size=100" => Response.ok.withJsonContent(sensorsJson)
          case _                                                          => Response.notFound
      },
      () => { val _ = closeCount.incrementAndGet() }
    )

    GlyphDash.runForOrigin("http://127.0.0.1:8080///", () => stub) { app =>
      Pilot.using(Size(80, 24))(backend => app.runWith(backend)) { pilot =>
        pilot.await("rendered hub is drawn")(pilot.screenText.contains("hubs/hall"))
        assert(pilot.screenText.contains("chillmate"))
        assert(pilot.screenText.contains("living-room"))
        assert(pilot.screenText.contains("temperature C"))
        assert(pilot.screenText.contains("23.4"))
        assert(closeCount.get() == 0)
        pilot.pressKey("q")
        assert(pilot.awaitTermination())
      }
    }

    assert(
      seenUrls.asScala.toVector == Vector(
        "http://127.0.0.1:8080/v1/hubs?page_size=100",
        "http://127.0.0.1:8080/v1/hubs/hall/sensors?page_size=100"
      )
    )
    assert(closeCount.get() == 1)

    val errorCloseCount = new AtomicInteger(0)
    val primary = new IllegalStateException("runner failed")
    val closeError = new IOException("close failed")
    val failingStub = GlyphDashTest.stubClient(
      _ => Response.ok.withJsonContent("""{"hubs":[]}"""),
      () => {
        val _ = errorCloseCount.incrementAndGet()
        throw closeError
      }
    )
    val thrown =
      try
        GlyphDash.runForOrigin("http://127.0.0.1:8080", () => failingStub)(_ => throw primary)
        None
      catch case err: Throwable => Some(err)
    assert(thrown.contains(primary))
    assert(errorCloseCount.get() == 1)
    assert(primary.getSuppressed.toVector == Vector(closeError))
  }

  test("runForOrigin quits immediately during an in-flight HTTP load and closes HttpSyncClient after the load finishes") {
    val started = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    val closed = new CountDownLatch(1)
    val closeCount = new AtomicInteger(0)
    val closedDuringSend = new AtomicBoolean(false)
    val released = new AtomicBoolean(false)

    val stub = GlyphDashTest.stubClient(
      _ => {
        started.countDown()
        released.set(release.await(5, TimeUnit.SECONDS))
        if closeCount.get() > 0 then closedDuringSend.set(true)
        Response.ok.withJsonContent("""{"hubs":[]}""")
      },
      () => {
        val _ = closeCount.incrementAndGet()
        closed.countDown()
      }
    )

    try
      GlyphDash.runForOrigin("http://127.0.0.1:8080", () => stub) { app =>
        Pilot.using(Size(80, 24))(backend => app.runWith(backend)) { pilot =>
          assert(started.await(5, TimeUnit.SECONDS))
          pilot.await("loading is drawn")(pilot.screenText.contains("reading hubs"))
          pilot.pressKey("q")
          assert(pilot.awaitTermination())
        }
      }
      assert(closeCount.get() == 0)
    finally release.countDown()

    assert(closed.await(5, TimeUnit.SECONDS))
    assert(released.get())
    assert(!closedDuringSend.get())
    assert(closeCount.get() == 1)
  }

  extension (pilot: Pilot)
    private def pressKey(key: String): Unit =
      val _ = pilot.press(key)

    private def awaitIdle(): Unit =
      val _ = pilot.waitForIdle()

    private def await(label: String)(condition: => Boolean): Unit =
      val _ = pilot.waitUntil(label)(condition)

object GlyphDashTest:
  def ready(generation: Int, hasMore: Boolean = false): DashView =
    val card = SensorCard(
      "living-room",
      "A4:C1:38:02:83:F4",
      Vector(GaugeReading("mijia_temperature_celsius", "23.4"))
    )
    val hub = HubCard(hubName(s"hubs/hall-$generation"), "http://192.168.1.20/metrics", Vector(card))
    DashView.Ready(Vector(hub), hasMore)

  def stubClient(handler: Request => Response, onClose: () => Unit): HttpSyncClient =
    new HttpSyncClient:
      override def config: HttpClientConfig = Http.client.noRetry
      override def send(request: Request): Response = handler(request)
      override def noRetry: HttpSyncClient = this
      override def withMaxRetry(maxRetry: Int): HttpSyncClient = this
      override def withConfig(newConfig: HttpClientConfig): HttpSyncClient = this
      override def close(): Unit = onClose()

  private def hubName(raw: String): HubName =
    HubName.from(raw).getOrElse(throw IllegalArgumentException(s"$raw is not a hub name"))
