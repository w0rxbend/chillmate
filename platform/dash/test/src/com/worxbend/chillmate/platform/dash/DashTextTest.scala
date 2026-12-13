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
    assert(GaugeLabel.of("caf\u00e9") == "metric")
    assert(GaugeLabel.of("temp_\u0661") == "metric")
    assert(GaugeLabel.of("\u6e29\u5ea6") == "metric")
    assert(GaugeLabel.of("\u0442\u0435\u043c\u043f") == "metric")
    assert(GaugeLabel.of("\u03b8\u03b5\u03c1\u03bc") == "metric")
    assert(GaugeLabel.of("\uff41\uff42") == "metric")
    assert(GaugeLabel.of(null) == "metric")
  }

  test("long custom gauge labels and non-ASCII metric names render safely within the 128-character limit") {
    val exact128Metric = "m" * 128
    val over128Metric = "m" * 129
    val over200Metric = "m" * 200
    assert(GaugeLabel.of(over128Metric) == over128Metric)

    val sensor = SensorCard(
      "caf\u00e9",
      "A4:C1:38:02:83:F4",
      Vector(
        GaugeReading(exact128Metric, "10.0"),
        GaugeReading(over200Metric, "12.5"),
        GaugeReading("caf\u00e9", "21.0")
      )
    )
    val hub = HubCard(DashJsonTest.hubName("hubs/hall"), "http://192.168.1.20/metrics", Vector(sensor))
    val lines = DashText.lines(DashView.Ready(Vector(hub), false))
    assert(
      lines == Vector(
        "chillmate",
        "hubs/hall",
        "  http://192.168.1.20/metrics",
        "  caf\u00e9  A4:C1:38:02:83:F4",
        s"    $exact128Metric 10.0",
        s"    $exact128Metric 12.5",
        "    metric           21.0"
      )
    )
  }

  test("visible preserves surrogate pairs across the 128 code-point cap and drops unpaired surrogates") {
    val thermometer = "\uD83C\uDF21"
    val boundaryInput = ("a" * 127) + thermometer + "z"
    val boundaryLine = DashText.lines(DashView.Failed(DashFailure.Problem(boundaryInput)))(1)
    assert(boundaryLine == ("a" * 127) + thermometer)
    assert(boundaryLine.codePointCount(0, boundaryLine.length) == 128)

    val allEmoji = thermometer * 129
    val emojiLine = DashText.lines(DashView.Failed(DashFailure.Problem(allEmoji)))(1)
    assert(emojiLine == thermometer * 128)
    assert(emojiLine.codePointCount(0, emojiLine.length) == 128)

    val withUnpaired = "a\uD83Cb\uDF21c\uD83C"
    assert(DashText.lines(DashView.Failed(DashFailure.Problem(withUnpaired))) == Vector("chillmate", "abc"))
    assert(DashText.lines(DashView.Failed(DashFailure.Problem("\uD83C\uD83C\uDF21\uD83C"))) == Vector("chillmate", thermometer))
    assert(DashText.lines(DashView.Failed(DashFailure.Problem("\uDF21\uD83C"))) == Vector("chillmate", "unknown"))
  }

  test("visible maps null inputs to unknown") {
    assert(DashText.lines(DashView.Failed(DashFailure.Problem(null))) == Vector("chillmate", "unknown"))

    val nullSensor = SensorCard(null, null, Vector(GaugeReading("custom_gauge", null)))
    val nullHub = HubCard(DashJsonTest.hubName("hubs/hall"), null, Vector(nullSensor))
    assert(
      DashText.lines(DashView.Ready(Vector(nullHub), false)) == Vector(
        "chillmate",
        "hubs/hall",
        "  unknown",
        "  unknown  unknown",
        "    custom_gauge     unknown"
      )
    )
  }

  test("visible strips Bidi format and Unicode separator characters while preserving accented letters and emoji") {
    val thermometer = "\uD83C\uDF21"
    val mixed = s"caf\u00e9\u202E-\u2066$thermometer\u2028line\u2029end\uDB40\uDC01"
    assert(DashText.lines(DashView.Failed(DashFailure.Problem(mixed))) == Vector("chillmate", s"caf\u00e9-${thermometer}lineend"))

    assert(DashText.lines(DashView.Failed(DashFailure.Problem("\u202E\u2066\u2028\u2029"))) == Vector("chillmate", "unknown"))

    val exact128 = "a" * 128
    val prefixed = "\u202E\u2066\u2028\u2029" + exact128 + "z"
    assert(DashText.lines(DashView.Failed(DashFailure.Problem(prefixed))) == Vector("chillmate", exact128))
  }

  test("DashView.fromDefect uses getSimpleName when available and falls back to getName for anonymous subclasses") {
    assert(DashView.fromDefect(new IllegalStateException("boom")) == DashView.Failed(DashFailure.Defect("IllegalStateException")))

    val anonymous = new RuntimeException("anon") {}
    assert(anonymous.getClass.getSimpleName.isEmpty)
    assert(DashView.fromDefect(anonymous) == DashView.Failed(DashFailure.Defect(anonymous.getClass.getName)))
  }
