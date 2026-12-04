package com.worxbend.chillmate.platform.dashglyphora

import com.worxbend.chillmate.platform.dash.DashFailure
import com.worxbend.chillmate.platform.dash.DashText
import com.worxbend.chillmate.platform.dash.DashView
import com.worxbend.chillmate.platform.dash.GaugeReading
import com.worxbend.chillmate.platform.dash.HubCard
import com.worxbend.chillmate.platform.dash.HubName
import com.worxbend.chillmate.platform.dash.SensorCard

import io.worxbend.tui.core.Size
import io.worxbend.tui.testsupport.Pilot
import wvlet.uni.test.UniTest

import java.util.concurrent.atomic.AtomicInteger

class GlyphDashTest extends UniTest:
  test("the screen shows the living-room gauge and r reloads") {
    val loads = new AtomicInteger
    val app = GlyphDash(() => GlyphDashTest.ready(loads.incrementAndGet()))
    Pilot.using(Size(80, 24))(backend => app.runWith(backend)) { pilot =>
      pilot.waitUntil("the gauge is drawn")(pilot.screenText.contains("23.4"))
      assert(pilot.screenText.contains("living-room"))
      assert(pilot.screenText.contains("temperature C"))
      val afterFirst = loads.get()
      pilot.press("r").waitForIdle()
      pilot.waitUntil("the reload is drawn")(loads.get() > afterFirst)
      pilot.press("q")
      assert(pilot.awaitTermination())
    }
  }

  test("a failed read stays on the error line") {
    val app = GlyphDash(() => DashView.Failed(DashFailure.Unreachable))
    Pilot.using(Size(80, 24))(backend => app.runWith(backend)) { pilot =>
      val sentence = DashText.sentence(DashFailure.Unreachable)
      pilot.waitUntil("the error is drawn")(pilot.screenText.contains(sentence))
      pilot.press("q")
      assert(pilot.awaitTermination())
    }
  }

  test("a defect in the loader is not shown as an outage") {
    val app = GlyphDash(() => throw IllegalStateException("broken loader"))
    Pilot.using(Size(80, 24))(backend => app.runWith(backend)) { pilot =>
      val sentence = DashText.sentence(DashFailure.Defect("IllegalStateException"))
      pilot.waitUntil("the defect is drawn")(pilot.screenText.contains(sentence))
      pilot.press("q")
      assert(pilot.awaitTermination())
    }
  }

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
