package com.worxbend.chillmate.platform.panel

import scala.util.control.NonFatal
import utest.*
import wvlet.uni.json.JSON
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

  private def isValidWireJson[P <: WirePage[?]](json: String)(using weaver: Weaver[P]): Boolean =
    try
      val parsed = JSON.parse(json)
      val decoded = weaver.fromJSONValue(parsed)
      WirePage.isValidDocument(decoded, parsed)
    catch case NonFatal(_) => false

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
    test("WirePage.isValidDocument accepts valid HubPage, SensorPage, and SamplePage documents") {
      val sensorsJson =
        s"""{"sensors":[{"name":"hubs/hall/sensors/s1","display_name":"hall","mac":"AA:BB","latest_samples":[${sample("mijia_temperature_celsius", "21.5")}]}],"next_page_token":"tok"}"""
      val samplesJson = s"""{"samples":[${sample("mijia_temperature_celsius", "21.5")}]}"""
      assert(isValidWireJson[HubPage](listHubs))
      assert(isValidWireJson[HubPage]("""{"hubs":[]}"""))
      assert(isValidWireJson[SensorPage](sensorsJson))
      assert(isValidWireJson[SamplePage](samplesJson))
    }
    test("WirePage.isValidDocument rejects missing or null collection envelopes and null row fields") {
      assert(!isValidWireJson[HubPage]("{}"))
      assert(!isValidWireJson[HubPage]("""{"hubs":null}"""))
      assert(!isValidWireJson[HubPage]("""{"hubs":[{}]}"""))
      assert(!isValidWireJson[HubPage]("""{"hubs":[{"name":null,"metrics_url":"u","create_time":"t","update_time":"t"}]}"""))
      assert(!isValidWireJson[HubPage]("""{"hubs":[{"name":"hubs/h","metrics_url":"u","create_time":null,"update_time":"t"}]}"""))
      assert(!isValidWireJson[HubPage]("""{"hubs":[{"name":"hubs/h","metrics_url":"u","create_time":"t","update_time":null}]}"""))

      assert(!isValidWireJson[SensorPage]("{}"))
      assert(!isValidWireJson[SensorPage]("""{"sensors":null}"""))
      assert(!isValidWireJson[SensorPage]("""{"sensors":[{"name":null,"display_name":"s","mac":"m","latest_samples":[]}]}"""))
      assert(!isValidWireJson[SensorPage]("""{"sensors":[{"name":"n","display_name":"s","mac":null,"latest_samples":[]}]}"""))
      assert(!isValidWireJson[SensorPage]("""{"sensors":[{"name":"n","display_name":"s","mac":"m","latest_samples":null}]}"""))
      assert(
        !isValidWireJson[SensorPage](
          """{"sensors":[{"name":"n","display_name":"s","mac":"m","latest_samples":[{"name":"s","metric":null,"value":1,"observed_at":"t","scrape":"c"}]}]}"""
        )
      )

      assert(!isValidWireJson[SamplePage]("{}"))
      assert(!isValidWireJson[SamplePage]("""{"samples":null}"""))
      assert(!isValidWireJson[SamplePage]("""{"samples":[{"name":null,"metric":"m","value":1,"observed_at":"t","scrape":"c"}]}"""))
      assert(!isValidWireJson[SamplePage]("""{"samples":[{"name":"n","metric":"m","value":1,"observed_at":null,"scrape":"c"}]}"""))
      assert(!isValidWireJson[SamplePage]("""{"samples":[{"name":"n","metric":"m","value":1,"observed_at":"t","scrape":null}]}"""))

      // Explicit null token inside Option[String] and non-object JSONValue roots are rejected
      val parsedOk = JSON.parse("""{"hubs":[]}""")
      assert(!WirePage.isValidDocument(HubPage(Seq.empty, Some(null)), parsedOk))
      assert(!WirePage.isValidDocument(HubPage(Seq.empty, None), JSON.parse("[]")))
      assert(!WirePage.isValidDocument(HubPage(Seq.empty, None), JSON.JSONNull()))
      assert(!isValidWireJson[HubPage]("null"))
    }
  }
