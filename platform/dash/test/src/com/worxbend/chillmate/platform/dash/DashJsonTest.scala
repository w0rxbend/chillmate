package com.worxbend.chillmate.platform.dash

import wvlet.uni.test.UniTest

class DashJsonTest extends UniTest:
  test("a hub list decodes the hub name and metrics url") {
    val expected = Page(Vector(HubRef(DashJsonTest.hubName("hubs/hall"), "http://192.168.1.20/metrics")), false)
    assert(DashJson.hubs(DashJsonTest.Hubs) == Right(expected))
  }

  test("a sensor list decodes the living-room gauges") {
    assert(DashJson.sensors(DashJsonTest.Sensors) == Right(Page(Vector(DashJsonTest.LivingRoom), false)))
  }

  test("an empty hub list is an empty page") {
    assert(DashJson.hubs("""{"hubs":[]}""") == Right(Page(Vector.empty, false)))
  }

  test("a hub name outside the pattern is rejected") {
    assert(DashJson.hubs("""{"hubs":[{"name":"hubs/../x","metrics_url":"u"}]}""") == Left(DashFailure.Rejected))
  }

  test("a problem document keeps its detail") {
    val failure = DashJson.failure(404, """{"detail":"The resource does not exist."}""")
    assert(failure == DashFailure.Problem("The resource does not exist."))
  }

  test("a body without a detail keeps the status") {
    assert(DashJson.failure(502, "gateway") == DashFailure.Status(502))
  }

  test("garbage json is rejected") {
    assert(DashJson.hubs("not-json") == Left(DashFailure.Rejected))
  }

  test("a page token means more pages") {
    assert(DashJson.hubs("""{"hubs":[],"next_page_token":"abc"}""") == Right(Page(Vector.empty, true)))
    assert(DashJson.hubs("""{"hubs":[],"next_page_token":""}""") == Right(Page(Vector.empty, false)))
    assert(DashJson.sensors("""{"sensors":[],"next_page_token":"s2"}""") == Right(Page(Vector.empty, true)))
    assert(DashJson.sensors("""{"sensors":[],"next_page_token":""}""") == Right(Page(Vector.empty, false)))
  }

  test("problem detail honors the 256-character cap and rejects empty or non-string detail") {
    val exact256 = "d" * 256
    assert(DashJson.failure(400, s"""{"detail":"$exact256"}""") == DashFailure.Problem(exact256))

    val over256 = "d" * 257
    assert(DashJson.failure(400, s"""{"detail":"$over256"}""") == DashFailure.Status(400))

    assert(DashJson.failure(400, """{"detail":""}""") == DashFailure.Status(400))
    assert(DashJson.failure(400, """{"detail":123}""") == DashFailure.Status(400))
    assert(DashJson.failure(502, "[]") == DashFailure.Status(502))
  }

  test("sensor decoding handles integer values, negative zero, and skips malformed sample entries") {
    val raw =
      """{"sensors":[{"name":"hubs/hall/sensors/loft","display_name":"loft","mac":"AA:BB:CC:DD:EE:FF",
        |"latest_samples":[
        |{"metric":"mijia_battery_percent","value":100},
        |{"metric":"mijia_temperature_celsius","value":-0.0},
        |{"metric":"mijia_humidity_percent","value":"not-a-number"},
        |"not-an-object"
        |]}]}""".stripMargin
    val expected = Page(
      Vector(
        SensorCard(
          "loft",
          "AA:BB:CC:DD:EE:FF",
          Vector(
            GaugeReading("mijia_battery_percent", "100"),
            GaugeReading("mijia_temperature_celsius", "0")
          )
        )
      ),
      false
    )
    assert(DashJson.sensors(raw) == Right(expected))
  }

  test("non-object roots and missing required fields are rejected") {
    assert(DashJson.hubs("[]") == Left(DashFailure.Rejected))
    assert(DashJson.hubs("""{"hubs":["not-an-object"]}""") == Left(DashFailure.Rejected))
    assert(DashJson.hubs("""{"hubs":[{"name":"hubs/hall"}]}""") == Left(DashFailure.Rejected))
    assert(DashJson.sensors("""{"sensors":[{"display_name":"loft","mac":"AA"}]}""") == Left(DashFailure.Rejected))
    assert(
      DashJson.sensors("""{"sensors":[{"display_name":"loft","mac":"AA","latest_samples":"bad"}]}""") ==
        Left(DashFailure.Rejected)
    )
  }

  test("Page is covariant in its row type") {
    val hubPage: Page[HubRef] = Page(Vector(HubRef(DashJsonTest.hubName("hubs/hall"), "http://192.168.1.20/metrics")), true)
    val widened: Page[Any] = hubPage
    assert(widened.rows.size == 1)
    assert(widened.hasMore)
  }

  test("HubName.from enforces length, character, and prefix boundaries") {
    val min4 = "hubs/abcd"
    val minWithHyphens = "hubs/a--0"
    val max63 = "hubs/" + ("a" * 63)
    assert(HubName.from(min4).map(_.value) == Some(min4))
    assert(HubName.from(minWithHyphens).map(_.value) == Some(minWithHyphens))
    assert(HubName.from(max63).map(_.value) == Some(max63))

    val invalid = Vector(
      "",
      "hall",
      "hubs/",
      "hubs/abc",
      "hubs/" + ("a" * 64),
      "hubs/1abc",
      "hubs/-abc",
      "hubs/abc-",
      "hubs/Hall",
      "hubs/hall_1",
      "hubs/h\u00e4ll",
      "hubs/hall/sub",
      "hubs/../hall",
      "hubs/hall\n"
    )
    invalid.foreach { raw =>
      assert(HubName.from(raw).isEmpty)
    }
    assert(HubName.from(null).isEmpty)
  }

  test("null and empty inputs are rejected cleanly") {
    assert(DashJson.hubs(null) == Left(DashFailure.Rejected))
    assert(DashJson.sensors(null) == Left(DashFailure.Rejected))
    assert(DashJson.failure(502, null) == DashFailure.Status(502))

    assert(DashJson.hubs("") == Left(DashFailure.Rejected))
    assert(DashJson.sensors("") == Left(DashFailure.Rejected))
    assert(DashJson.failure(502, "") == DashFailure.Status(502))
  }

  test("overflowing JSON numbers in sample values are skipped without failing finite readings") {
    val raw =
      """{"sensors":[{"name":"hubs/hall/sensors/loft","display_name":"loft","mac":"AA:BB:CC:DD:EE:FF",
        |"latest_samples":[
        |{"metric":"too_high","value":1e400},
        |{"metric":"too_low","value":-1e400},
        |{"metric":"mijia_temperature_celsius","value":23.4}
        |]}]}""".stripMargin
    val expected = Page(
      Vector(
        SensorCard(
          "loft",
          "AA:BB:CC:DD:EE:FF",
          Vector(GaugeReading("mijia_temperature_celsius", "23.4"))
        )
      ),
      false
    )
    assert(DashJson.sensors(raw) == Right(expected))
  }

  test("HubName provides an Ordering for sorting") {
    val cellar = DashJsonTest.hubName("hubs/cellar")
    val hall = DashJsonTest.hubName("hubs/hall")
    val loft = DashJsonTest.hubName("hubs/loft")
    val ord = summon[Ordering[HubName]]
    assert(ord.compare(cellar, hall) < 0)
    assert(ord.compare(hall, hall) == 0)
    assert(ord.compare(loft, hall) > 0)
    assert(Vector(loft, cellar, hall).sorted == Vector(cellar, hall, loft))
  }

object DashJsonTest:
  val LivingRoom: SensorCard = SensorCard(
    "living-room",
    "A4:C1:38:02:83:F4",
    Vector(
      GaugeReading("mijia_temperature_celsius", "23.4"),
      GaugeReading("mijia_humidity_percent", "46.7")
    )
  )

  val Hubs: String =
    """{"hubs":[{"name":"hubs/hall","metrics_url":"http://192.168.1.20/metrics",
      |"create_time":"2026-12-03T00:00:00Z","update_time":"2026-12-03T00:00:00Z"}]}""".stripMargin

  val Sensors: String =
    """{"sensors":[{"name":"hubs/hall/sensors/living-room","display_name":"living-room",
      |"mac":"A4:C1:38:02:83:F4","latest_samples":[
      |{"name":"hubs/hall/sensors/living-room/samples/1","metric":"mijia_temperature_celsius","value":23.4,
      |"observed_at":"2026-12-03T00:00:00Z","scrape":"hubs/hall/scrapes/1"},
      |{"name":"hubs/hall/sensors/living-room/samples/2","metric":"mijia_humidity_percent","value":46.7,
      |"observed_at":"2026-12-03T00:00:00Z","scrape":"hubs/hall/scrapes/1"}
      |]}]}""".stripMargin

  def hubName(raw: String): HubName =
    HubName.from(raw).getOrElse(throw IllegalArgumentException(s"$raw is not a hub name"))
