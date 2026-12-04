package com.worxbend.chillmate.platform.panel

import utest.*

object PanelPathsTest extends TestSuite:
  val tests: Tests = Tests {
    test("the hub list has no query on the first page") {
      assert(PanelPaths.hubs(None) == "/v1/hubs")
    }
    test("a page token is encoded into the query") {
      assert(PanelPaths.hubs(Some("a/b")) == "/v1/hubs?page_token=a%2Fb")
    }
    test("the sensor list uses the last segment of the hub name") {
      assert(PanelPaths.sensors("hubs/hall", None) == "/v1/hubs/hall/sensors")
    }
    test("one sensor uses the last segments of both names") {
      assert(PanelPaths.sensor("hubs/hall", "hubs/hall/sensors/living room") == "/v1/hubs/hall/sensors/living%20room")
    }
    test("the sample path carries the metric, the interval, and the token") {
      val interval = Interval("2026-12-04T11:00:00.000Z", "2026-12-04T12:00:00.000Z")
      val query = SampleQuery("hubs/hall", "living", "mijia_temperature_celsius", interval)
      val path = PanelPaths.samples(query, Some("t1"))
      val expected = "/v1/hubs/hall/sensors/living/samples?metric=mijia_temperature_celsius" +
        "&interval_start=2026-12-04T11%3A00%3A00.000Z&interval_end=2026-12-04T12%3A00%3A00.000Z&page_token=t1"
      assert(path == expected)
    }
  }
