package com.worxbend.chillmate.platform.dashglyphora

import com.worxbend.chillmate.platform.dash.DashFailure
import com.worxbend.chillmate.platform.dash.DashView
import com.worxbend.chillmate.platform.dash.GaugeReading
import com.worxbend.chillmate.platform.dash.HubCard
import com.worxbend.chillmate.platform.dash.HubName
import com.worxbend.chillmate.platform.dash.SensorCard

import io.worxbend.tui.core.Size
import io.worxbend.tui.testsupport.Pilot
import wvlet.uni.test.UniTest

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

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
    val app = GlyphDash(() =>
      assert(release.await(5, TimeUnit.SECONDS))
      GlyphDashTest.ready(1)
    )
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
    val app = GlyphDash(() =>
      val current = loads.incrementAndGet()
      if current == 1 then
        firstStarted.countDown()
        assert(releaseFirst.await(5, TimeUnit.SECONDS))
        try GlyphDashTest.ready(1)
        finally firstFinished.countDown()
      else GlyphDashTest.ready(current)
    )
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
  }

  test("a slower earlier defect does not overwrite a newer successful reload") {
    val loads = new AtomicInteger
    val firstStarted = new CountDownLatch(1)
    val releaseFirst = new CountDownLatch(1)
    val firstFinished = new CountDownLatch(1)
    val app = GlyphDash(() =>
      val current = loads.incrementAndGet()
      if current == 1 then
        firstStarted.countDown()
        assert(releaseFirst.await(5, TimeUnit.SECONDS))
        try throw IllegalStateException("stale failure")
        finally firstFinished.countDown()
      else GlyphDashTest.ready(current)
    )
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
    Pilot.using(Size(80, 24))(backend => app.runWith(backend)) { pilot =>
      assert(started.await(5, TimeUnit.SECONDS))
      pilot.await("loading is drawn")(pilot.screenText.contains("reading hubs"))
      pilot.pressKey("q")
      assert(pilot.awaitTermination())
    }
    release.countDown()
    assert(finished.await(5, TimeUnit.SECONDS))
  }

  extension (pilot: Pilot)
    private def pressKey(key: String): Unit =
      val _ = pilot.press(key)

    private def awaitIdle(): Unit =
      val _ = pilot.waitForIdle()

    private def await(label: String)(condition: => Boolean): Unit =
      val _ = pilot.waitUntil(label)(condition)

object GlyphDashTest:
  def ready(generation: Int): DashView =
    val card = SensorCard(
      "living-room",
      "A4:C1:38:02:83:F4",
      Vector(GaugeReading("mijia_temperature_celsius", "23.4"))
    )
    val hub = HubCard(hubName(s"hubs/hall-$generation"), "http://192.168.1.20/metrics", Vector(card))
    DashView.Ready(Vector(hub), false)

  private def hubName(raw: String): HubName =
    HubName.from(raw).getOrElse(throw IllegalArgumentException(s"$raw is not a hub name"))
