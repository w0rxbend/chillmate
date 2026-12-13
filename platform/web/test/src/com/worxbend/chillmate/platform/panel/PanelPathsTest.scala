package com.worxbend.chillmate.platform.panel

import utest.*

object PanelPathsTest extends TestSuite:
  val tests: Tests = Tests {
    test("the hub list asks for the largest page") {
      assert(PanelPaths.hubs(None) == "/v1/hubs?page_size=1000")
    }
    test("a page token is encoded into the query") {
      assert(PanelPaths.hubs(Some("a/b")) == "/v1/hubs?page_size=1000&page_token=a%2Fb")
    }
    test("the sensor list uses the last segment of the hub name") {
      assert(PanelPaths.sensors("hubs/hall", None) == "/v1/hubs/hall/sensors?page_size=1000")
    }
    test("the sample path carries the metric, the interval, and the token") {
      val interval = Interval("2026-12-04T11:00:00.000Z", "2026-12-04T12:00:00.000Z")
      val query = SampleQuery("hubs/hall", RoomId("hubs/hall/sensors/living room"), Gauge.Temperature, interval)
      val path = PanelPaths.samples(query, Some("t1"))
      val expected = "/v1/hubs/hall/sensors/living%20room/samples?metric=mijia_temperature_celsius" +
        "&interval_start=2026-12-04T11%3A00%3A00.000Z&interval_end=2026-12-04T12%3A00%3A00.000Z" +
        "&page_size=1000&page_token=t1"
      assert(path == expected)
    }
    test("dot-segments and null wire names are safely encoded without path traversal") {
      val interval = Interval("2026-12-04T11:00:00.000Z", "2026-12-04T12:00:00.000Z")
      assert(PanelPaths.sensors(".", None) == "/v1/hubs/%2E/sensors?page_size=1000")
      assert(PanelPaths.sensors("..", None) == "/v1/hubs/%2E%2E/sensors?page_size=1000")
      assert(PanelPaths.sensors("hubs/..", None) == "/v1/hubs/%2E%2E/sensors?page_size=1000")
      assert(PanelPaths.sensors(null, None) == "/v1/hubs//sensors?page_size=1000")
      val query = SampleQuery("hubs/.", RoomId("hubs/hall/sensors/.."), Gauge.Humidity, interval)
      assert(
        PanelPaths
          .samples(query, None)
          .startsWith("/v1/hubs/%2E/sensors/%2E%2E/samples?metric=mijia_humidity_percent")
      )
    }
    test("valid emoji surrogate pairs and BMP Unicode encode without corruption") {
      val interval = Interval("2026-12-04T11:00:00.000Z", "2026-12-04T12:00:00.000Z")
      assert(PanelPaths.sensors("hubs/🏠", Some("tok🏠")) == "/v1/hubs/%F0%9F%8F%A0/sensors?page_size=1000&page_token=tok%F0%9F%8F%A0")
      val query = SampleQuery("hubs/🏠", RoomId("hubs/🏠/sensors/café-🌡️"), Gauge.Temperature, interval)
      assert(PanelPaths.samples(query, None).startsWith("/v1/hubs/%F0%9F%8F%A0/sensors/caf%C3%A9-%F0%9F%8C%A1%EF%B8%8F/samples?"))
      val bmpBoundary = "\uD7FF\uE000\uD800\uDC00\uDBFF\uDFFF"
      assert(PanelPaths.sanitizeSurrogates(bmpBoundary) == bmpBoundary)
    }
    test("unpaired high and low surrogates in segments and tokens are sanitized instead of throwing URIError") {
      val interval = Interval("2026-12-04T11:00:00.000Z", "2026-12-04T12:00:00.000Z")
      assert(PanelPaths.hubs(Some("tok\uD83D")) == "/v1/hubs?page_size=1000&page_token=tok%EF%BF%BD")
      assert(PanelPaths.sensors("hubs/\uDE00bad", Some("\uD800")) == "/v1/hubs/%EF%BF%BDbad/sensors?page_size=1000&page_token=%EF%BF%BD")
      val query = SampleQuery("hubs/a\uD83D", RoomId("hubs/a/sensors/\uDE00\uD83C\uDFE0\uD83D"), Gauge.Humidity, interval)
      assert(
        PanelPaths
          .samples(query, Some("t\uDE00"))
          .startsWith("/v1/hubs/a%EF%BF%BD/sensors/%EF%BF%BD%F0%9F%8F%A0%EF%BF%BD/samples?")
      )
      assert(PanelPaths.samples(query, Some("t\uDE00")).endsWith("&page_token=t%EF%BF%BD"))
      assert(PanelPaths.sanitizeSurrogates("") == "")
      assert(PanelPaths.sanitizeSurrogates("\uDE00\uD83D") == "\uFFFD\uFFFD")
      assert(PanelPaths.sanitizeSurrogates("\uD83D\uD83C\uDFE0") == "\uFFFD\uD83C\uDFE0")
    }
  }
