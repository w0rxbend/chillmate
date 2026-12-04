package com.worxbend.chillmate.platform.panel

import utest.*
import wvlet.uni.weaver.Weaver

object WireDecodeTest extends TestSuite:
  private val listHubs: String =
    """{
      |  "hubs": [
      |    {
      |      "name": "hubs/hall",
      |      "metrics_url": "http://192.168.1.50/metrics",
      |      "create_time": "2026-12-02T15:00:00Z",
      |      "update_time": "2026-12-02T15:00:00Z"
      |    }
      |  ]
      |}""".stripMargin

  private def sample(metric: String, value: String): String =
    s"""{"name":"n","metric":"$metric","value":$value,""" +
      """"observed_at":"2026-12-02T15:00:00Z","scrape":"s"}"""

  val tests: Tests = Tests {
    test("a hub page decodes the hub name") {
      assert(Weaver.fromJson[HubPage](listHubs).hubs.head.name == "hubs/hall")
    }
    test("a hub page without a token has no next page") {
      assert(Weaver.fromJson[HubPage](listHubs).next_page_token.isEmpty)
    }
    test("a whole number value decodes as a double") {
      assert(Weaver.fromJson[SampleRow](sample("mijia_battery_percent", "87")).value == 87.0)
    }
    test("a fractional value keeps its digits") {
      assert(Weaver.fromJson[SampleRow](sample("mijia_temperature_celsius", "23.4")).value == 23.4)
    }
  }
