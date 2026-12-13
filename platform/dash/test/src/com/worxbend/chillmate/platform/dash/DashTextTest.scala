package com.worxbend.chillmate.platform.dash

import wvlet.uni.test.UniTest

class DashTextTest extends UniTest:
  test("a ready hub shows the gauge label and value") {
    val hub = HubCard(DashJsonTest.hubName("hubs/hall"), "http://192.168.1.20/metrics", Vector(DashJsonTest.LivingRoom))
    val text = DashText.text(DashView.Ready(Vector(hub), false))
    assert(text.contains("    temperature C    23.4"))
  }

  test("an empty dashboard says no hubs are stored") {
    assert(DashText.lines(DashView.Empty) == Vector("chillmate", "no hubs stored"))
  }

  test("a loading dashboard shows reading hubs") {
    assert(DashText.lines(DashView.Loading) == Vector("chillmate", "reading hubs"))
  }

  test("a ready dashboard with more pages says so on the last line") {
    assert(DashText.lines(DashView.Ready(Vector.empty, true)) == Vector("chillmate", "more pages were not loaded"))
  }

  test("a hub without sensors and a sensor without gauges render literal placeholders") {
    val emptyHub = HubCard(DashJsonTest.hubName("hubs/hall"), "http://192.168.1.20/metrics", Vector.empty)
    assert(
      DashText.lines(DashView.Ready(Vector(emptyHub), false)) == Vector(
        "chillmate",
        "hubs/hall",
        "  http://192.168.1.20/metrics",
        "  no sensors stored"
      )
    )

    val bareSensor = SensorCard("living-room", "A4:C1:38:02:83:F4", Vector.empty)
    val hubWithBare = HubCard(DashJsonTest.hubName("hubs/hall"), "http://192.168.1.20/metrics", Vector(bareSensor))
    assert(
      DashText.lines(DashView.Ready(Vector(hubWithBare), false)) == Vector(
        "chillmate",
        "hubs/hall",
        "  http://192.168.1.20/metrics",
        "  living-room  A4:C1:38:02:83:F4",
        "    no gauges stored"
      )
    )
  }

  test("a problem shows its detail") {
    assert(DashText.sentence(DashFailure.Problem("The resource does not exist.")) == "The resource does not exist.")
  }

  test("a status failure names the HTTP status") {
    assert(DashText.sentence(DashFailure.Status(502)) == "The platform returned HTTP 502.")
  }

  test("an unreachable platform keeps its sentence") {
    assert(DashText.sentence(DashFailure.Unreachable) == "The platform could not be reached.")
  }

  test("rejected, bad origin, and defect failures render literal sentences") {
    assert(DashText.sentence(DashFailure.Rejected) == "The platform document was rejected.")
    assert(DashText.sentence(DashFailure.BadOrigin) == "The platform origin must be an http URL.")
    assert(
      DashText.sentence(DashFailure.Defect("IllegalStateException")) ==
        "The dashboard failed with IllegalStateException."
    )
  }

  test("a control character in a failure detail is not drawn") {
    val lines = DashText.lines(DashView.Failed(DashFailure.Problem("bad\u001b[2Jname")))
    assert(lines == Vector("chillmate", "bad[2Jname"))
  }

  test("visible fields truncate at 128 printable characters and map all-control or empty text to unknown") {
    val exact128 = "a" * 128
    assert(DashText.lines(DashView.Failed(DashFailure.Problem(exact128))) == Vector("chillmate", exact128))

    val over128 = exact128 + "b"
    assert(DashText.lines(DashView.Failed(DashFailure.Problem(over128))) == Vector("chillmate", exact128))

    val withControlPrefix = "\u001b\u0007" + exact128 + "z"
    assert(DashText.lines(DashView.Failed(DashFailure.Problem(withControlPrefix))) == Vector("chillmate", exact128))

    assert(DashText.lines(DashView.Failed(DashFailure.Problem("\u001b\u0007\n\r\t"))) == Vector("chillmate", "unknown"))
    assert(DashText.lines(DashView.Failed(DashFailure.Problem(""))) == Vector("chillmate", "unknown"))

    val controlSensor = SensorCard("\u001b\u0007", "\n\t", Vector(GaugeReading("custom_gauge", "\u0000")))
    val controlHub = HubCard(DashJsonTest.hubName("hubs/hall"), "\r\n", Vector(controlSensor))
    assert(
      DashText.lines(DashView.Ready(Vector(controlHub), false)) == Vector(
        "chillmate",
        "hubs/hall",
        "  unknown",
        "  unknown  unknown",
        "    custom_gauge     unknown"
      )
    )
  }

  test("GaugeLabel maps known metrics, safe custom metrics, and falls back to metric for unsafe names") {
    assert(GaugeLabel.of("mijia_temperature_celsius") == "temperature C")
    assert(GaugeLabel.of("mijia_humidity_percent") == "humidity %")
    assert(GaugeLabel.of("mijia_battery_percent") == "battery %")
    assert(GaugeLabel.of("mijia_weight_kilograms") == "weight kg")
    assert(GaugeLabel.of("mijia_rssi_dbm") == "rssi dBm")
    assert(GaugeLabel.of("mijia_reading_age_seconds") == "age s")
    assert(GaugeLabel.of("custom_metric_2") == "custom_metric_2")
    assert(GaugeLabel.of("") == "metric")
    assert(GaugeLabel.of("bad-metric") == "metric")
    assert(GaugeLabel.of("bad metric") == "metric")
    assert(GaugeLabel.of("bad\u001bmetric") == "metric")
    assert(GaugeLabel.of("a.b") == "metric")
  }
