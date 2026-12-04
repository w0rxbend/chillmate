package com.worxbend.chillmate.platform.panel

import utest.*

object ScreenTest extends TestSuite:
  private val hall: Selection = Selection(Some("hubs/hall"), Some("living"), Some("mijia_rssi_dbm"), Window.Day)

  private def reading(metric: String): SampleRow = SampleRow("n", metric, 1d, "2026-12-04T12:00:00Z", "s")

  private val withSamples: Screen =
    Screen.start(hall).copy(samples = Paged(Vector(reading("mijia_rssi_dbm")), Some("t1"), Phase.Ready))

  val tests: Tests = Tests {
    test("the start screen loads hubs and leaves the rest idle") {
      val screen = Screen.start(hall)
      assert(screen.hubs.phase == Phase.Loading)
      assert(Vector(screen.sensors.phase, screen.nowPhase, screen.samples.phase).forall(_ == Phase.Ready))
    }
    test("picking a hub clears the sensor, the metric, and the samples") {
      val screen = withSamples.hubSelected("hubs/den")
      assert(screen.selection == Selection(Some("hubs/den"), None, None, Window.Day))
      assert(screen.sensors == Paged.empty[SensorRow](Phase.Loading))
      assert(screen.samples == Paged.empty[SampleRow](Phase.Ready))
    }
    test("picking a sensor clears the metric and the readings") {
      val screen = withSamples.sensorSelected("kitchen")
      assert(screen.selection == hall.copy(sensor = Some("kitchen"), metric = None))
      assert(screen.now.isEmpty && screen.samples.rows.isEmpty)
    }
    test("picking a window clears the samples") {
      val screen = withSamples.windowSelected(Window.Week)
      assert(screen.selection.window == Window.Week && screen.samples.token.isEmpty)
    }
    test("latest readings keep the chosen metric when it is reported") {
      val screen = withSamples.latestBegun.latestReceived(Vector(reading("mijia_rssi_dbm")))
      assert(screen.selection.metric == Some("mijia_rssi_dbm"))
      assert(screen.samples == Paged.empty[SampleRow](Phase.Loading))
    }
    test("latest readings fall back to temperature") {
      val rows = Vector(reading("mijia_humidity_percent"), reading(Gauge.Temperature.metric))
      val screen = withSamples.latestReceived(rows)
      assert(screen.selection.metric == Some(Gauge.Temperature.metric))
    }
    test("latest readings without a metric settle the samples") {
      val screen = withSamples.latestBegun.latestReceived(Vector.empty)
      assert(screen.selection.metric.isEmpty)
      assert(screen.samples.phase == Phase.Ready)
    }
    test("a failed latest read empties the readings and settles the samples") {
      val screen = withSamples.latestBegun.latestFailed(Some(502))
      assert(screen.nowPhase == Phase.Failed(Some(502)) && screen.samples.phase == Phase.Ready)
    }
    test("a sensor reply is in scope only for the same hub") {
      assert(Screen.SensorLane.isSameScope(hall, hall.copy(sensor = None)))
      assert(!Screen.SensorLane.isSameScope(hall, hall.copy(hub = Some("hubs/den"))))
    }
    test("a sample reply is out of scope once the metric changes") {
      assert(!Screen.SampleLane.isSameScope(hall, hall.copy(metric = Some("mijia_battery_percent"))))
    }
    test("a sensor read is out of scope once the sensor changes") {
      assert(!hall.isSameSensor(hall.copy(sensor = Some("kitchen"))))
    }
  }
