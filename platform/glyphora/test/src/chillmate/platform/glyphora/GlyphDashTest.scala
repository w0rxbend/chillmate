package chillmate.platform.glyphora

import chillmate.platform.board.BoardView
import chillmate.platform.board.GaugeReading
import chillmate.platform.board.HubCard
import chillmate.platform.board.SensorCard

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
    val app = GlyphDash(() => BoardView.Failed("The platform could not be reached."))
    Pilot.using(Size(80, 24))(backend => app.runWith(backend)) { pilot =>
      pilot.waitUntil("the error is drawn")(pilot.screenText.contains("could not be reached"))
      pilot.press("q")
      assert(pilot.awaitTermination())
    }
  }

object GlyphDashTest:
  def ready(generation: Int): BoardView =
    val card = SensorCard(
      "living-room",
      "A4:C1:38:02:83:F4",
      Vector(GaugeReading("mijia_temperature_celsius", "23.4"))
    )
    BoardView.Ready(Vector(HubCard(s"hubs/hall-$generation", "http://192.168.1.20/metrics", Vector(card))), false)
