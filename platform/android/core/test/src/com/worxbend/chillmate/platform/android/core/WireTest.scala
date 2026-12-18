package com.worxbend.chillmate.platform.android.core

import wvlet.uni.test.UniTest

class WireTest extends UniTest:
  test("the openapi hub example decodes, and unknown fields are ignored") {
    val text =
      """{"hubs":[{"name":"hubs/hall","metrics_url":"http://192.168.1.50/metrics",
        |"create_time":"2026-12-02T15:00:00Z","update_time":"2026-12-02T15:00:00Z","extra":{"x":[1]}}]}""".stripMargin
    assert(Wire.hubs(text) == Right(Page(Vector(HubRow("hubs/hall")), None)))
  }

  test("the openapi sensor example decodes all six samples") {
    val page = Wire.sensors(WireTest.SensorPage)
    assert(page.map(_.rows.length) == Right(1))
    val sensor = page.toOption.get.rows.head
    assert(sensor.name == "hubs/hall/sensors/living-room")
    assert(sensor.displayName == "living-room")
    assert(sensor.mac == "A4:C1:38:02:83:F4")
    assert(sensor.latest.map(_.metric).length == 6)
    assert(sensor.latest.head == SampleRow("mijia_temperature_celsius", 23.4, "2026-12-02T15:04:05Z"))
  }

  test("next_page_token: a string continues; absent, null, or empty ends the list") {
    assert(Wire.samples("""{"samples":[],"next_page_token":"Af9k2QmL8s"}""").map(_.token) == Right(Some("Af9k2QmL8s")))
    assert(Wire.samples("""{"samples":[]}""").map(_.token) == Right(None))
    assert(Wire.samples("""{"samples":[],"next_page_token":null}""").map(_.token) == Right(None))
    assert(Wire.samples("""{"samples":[],"next_page_token":""}""").map(_.token) == Right(None))
    assert(Wire.samples("""{"samples":[],"next_page_token":7}""") == Left(LoadFailure.BadDocument))
  }

  test("a missing rows field, a non-array, or a non-object row is a bad document") {
    assert(Wire.hubs("""{}""") == Left(LoadFailure.BadDocument))
    assert(Wire.hubs("""{"hubs":{}}""") == Left(LoadFailure.BadDocument))
    assert(Wire.hubs("""{"hubs":[1]}""") == Left(LoadFailure.BadDocument))
    assert(Wire.hubs("""[]""") == Left(LoadFailure.BadDocument))
    assert(Wire.hubs("""not json""") == Left(LoadFailure.BadDocument))
    assert(Wire.hubs(null) == Left(LoadFailure.BadDocument))
  }

  test("a row without a field the app reads rejects the page") {
    assert(Wire.hubs("""{"hubs":[{"name":""}]}""") == Left(LoadFailure.BadDocument))
    assert(Wire.hubs("""{"hubs":[{"metrics_url":"u"}]}""") == Left(LoadFailure.BadDocument))
    assert(Wire.sensors("""{"sensors":[{"name":"s","display_name":"d","latest_samples":[]}]}""") == Left(LoadFailure.BadDocument))
    assert(Wire.sensors("""{"sensors":[{"name":"s","display_name":"d","mac":"m"}]}""") == Left(LoadFailure.BadDocument))
    assert(Wire.samples("""{"samples":[{"metric":"m","value":"1","observed_at":"t"}]}""") == Left(LoadFailure.BadDocument))
    assert(Wire.samples("""{"samples":[{"metric":"m","value":1e999,"observed_at":"t"}]}""") == Left(LoadFailure.BadDocument))
    assert(Wire.samples("""{"samples":[{"metric":"m","value":1}]}""") == Left(LoadFailure.BadDocument))
  }

  test("integer and negative values decode as doubles") {
    val text = """{"samples":[{"metric":"mijia_rssi_dbm","value":-70,"observed_at":"t"}]}"""
    assert(Wire.samples(text).map(_.rows.head.value) == Right(-70d))
  }

  test("a problem document gives its detail, capped at 256 characters") {
    assert(Wire.problemDetail("""{"type":"tag:x","detail":"The resource does not exist."}""") == Some("The resource does not exist."))
    assert(Wire.problemDetail(s"""{"detail":"${"d" * 256}"}""").map(_.length) == Some(256))
    assert(Wire.problemDetail(s"""{"detail":"${"d" * 257}"}""") == None)
    assert(Wire.problemDetail("""{"detail":""}""") == None)
    assert(Wire.problemDetail("""{"detail":3}""") == None)
    assert(Wire.problemDetail("gateway") == None)
  }

object WireTest:
  val SensorPage: String =
    """{"sensors":[{"name":"hubs/hall/sensors/living-room","display_name":"living-room","mac":"A4:C1:38:02:83:F4",
      |"latest_samples":[
      |{"name":"hubs/hall/sensors/living-room/samples/a1","metric":"mijia_temperature_celsius","value":23.4,"observed_at":"2026-12-02T15:04:05Z","scrape":"hubs/hall/scrapes/b2"},
      |{"name":"hubs/hall/sensors/living-room/samples/a2","metric":"mijia_humidity_percent","value":46.7,"observed_at":"2026-12-02T15:04:05Z","scrape":"hubs/hall/scrapes/b2"},
      |{"name":"hubs/hall/sensors/living-room/samples/a3","metric":"mijia_battery_percent","value":87,"observed_at":"2026-12-02T15:04:05Z","scrape":"hubs/hall/scrapes/b2"},
      |{"name":"hubs/hall/sensors/living-room/samples/a4","metric":"mijia_weight_kilograms","value":71.5,"observed_at":"2026-12-02T15:04:05Z","scrape":"hubs/hall/scrapes/b2"},
      |{"name":"hubs/hall/sensors/living-room/samples/a5","metric":"mijia_rssi_dbm","value":-70,"observed_at":"2026-12-02T15:04:05Z","scrape":"hubs/hall/scrapes/b2"},
      |{"name":"hubs/hall/sensors/living-room/samples/a6","metric":"mijia_reading_age_seconds","value":12,"observed_at":"2026-12-02T15:04:05Z","scrape":"hubs/hall/scrapes/b2"}
      |]}]}""".stripMargin
