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
