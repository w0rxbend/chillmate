package chillmate.platform.panel

import utest.*
import wvlet.uni.weaver.Weaver

object ListHubsDecodeTest extends TestSuite:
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

  val tests: Tests = Tests {
    test("nameIsHubsHall") {
      val decoded = Weaver.fromJson[HubPage](listHubs)
      assert(decoded.hubs.head.name == "hubs/hall")
      assert(decoded.next_page_token.isEmpty)
    }
    test("wholeAndFraction") {
      val whole = Weaver.fromJson[SampleRow](
        """{"name":"n","metric":"mijia_battery_percent","value":87,"observed_at":"2026-12-02T15:00:00Z","scrape":"s"}"""
      )
      val fraction = Weaver.fromJson[SampleRow](
        """{"name":"n","metric":"mijia_temperature_celsius","value":23.4,"observed_at":"2026-12-02T15:00:00Z","scrape":"s"}"""
      )
      assert(whole.value == 87.0)
      assert(fraction.value == 23.4)
    }
  }
