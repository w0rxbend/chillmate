package com.worxbend.chillmate.platform.dashuni

import com.worxbend.chillmate.platform.dash.DashView
import com.worxbend.chillmate.platform.dash.GaugeReading
import com.worxbend.chillmate.platform.dash.HubCard
import com.worxbend.chillmate.platform.dash.HubName
import com.worxbend.chillmate.platform.dash.SensorCard

import wvlet.uni.cli.TerminalIO
import wvlet.uni.cli.TerminalSize
import wvlet.uni.cli.term.TerminalConfig
import wvlet.uni.cli.term.TerminalEmulator
import wvlet.uni.test.UniTest

import java.util.concurrent.atomic.AtomicInteger

class DashSessionTest extends UniTest:
  test("a tty screen shows the gauge and r reloads") {
    val loads = new AtomicInteger
    val io = TerminalIO.inMemory(Seq("r".getBytes, "q".getBytes), TerminalSize(80, 24), true)
    DashSession.run(io, () => DashSessionTest.view(loads.incrementAndGet()), identity)
    val term = TerminalEmulator(TerminalConfig().withSize(80, 24))
    term.write(io.output)
    val shown = term.screen.text
    assert(shown.contains("living-room"))
    assert(shown.contains("23.4"))
    assert(shown.contains("q quit"))
    assert(loads.get() == 2)
  }

  test("a pipe prints one plain frame") {
    val io = TerminalIO.inMemory(Seq.empty, TerminalSize(80, 24), false)
    DashSession.run(io, () => DashSessionTest.view(1), identity)
    assert(io.output.contains("living-room"))
    assert(!io.output.contains("\u001b[2J"))
  }

object DashSessionTest:
  def view(generation: Int): DashView =
    val gauge = GaugeReading("mijia_temperature_celsius", "23.4")
    val card = SensorCard("living-room", "A4:C1:38:02:83:F4", Vector(gauge))
    val hub = HubCard(hubName(s"hubs/hall-$generation"), "http://192.168.1.20/metrics", Vector(card))
    DashView.Ready(Vector(hub), false)

  private def hubName(raw: String): HubName =
    HubName.from(raw).getOrElse(throw IllegalArgumentException(s"$raw is not a hub name"))
