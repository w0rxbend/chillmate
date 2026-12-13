package com.worxbend.chillmate.platform.panel

import scala.util.control.NonFatal
import utest.*
import wvlet.uni.json.JSON
import wvlet.uni.json.JSON.JSONArray
import wvlet.uni.json.JSON.JSONDouble
import wvlet.uni.json.JSON.JSONObject
import wvlet.uni.json.JSON.JSONString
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
        s"""{"sensors":[{"name":"hubs/hall/sensors/s1","display_name":"hall","mac":"AA:BB","extra_row":1,"latest_samples":[${sample("mijia_temperature_celsius", "21.5")},${sample("mijia_battery_percent", "87")}]}],"next_page_token":"tok","extra_env":true}"""
      val samplesJson =
        s"""{"samples":[{"name":"n","metric":"mijia_temperature_celsius","value":-0.5,"observed_at":"2026-12-02T15:00:00Z","scrape":"s","extra":[]}],"next_page_token":null}"""
      val hubsWithNullTokenAndExtras =
        """{"hubs":[{"name":"hubs/hall","metrics_url":"http://192.168.1.50/metrics","create_time":"2026-12-02T15:00:00Z","update_time":"2026-12-02T15:00:00Z","extra":"ok"}],"next_page_token":null,"unknown":123}"""
      assert(isValidWireJson[HubPage](listHubs))
      assert(isValidWireJson[HubPage]("""{"hubs":[]}"""))
      assert(isValidWireJson[HubPage](hubsWithNullTokenAndExtras))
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
    test("WirePage.isValidDocument rejects missing, null, boolean, string, and non-finite sample values") {
      val badSamples = Vector(
        """{"name":"n","metric":"mijia_temperature_celsius","observed_at":"2026-12-02T15:00:00Z","scrape":"s"}""",
        sample("mijia_temperature_celsius", "null"),
        sample("mijia_temperature_celsius", "false"),
        sample("mijia_temperature_celsius", "true"),
        sample("mijia_temperature_celsius", """"21.5""""),
        sample("mijia_temperature_celsius", "{}"),
        sample("mijia_temperature_celsius", "[]"),
      )
      badSamples.foreach { rawSample =>
        assert(!isValidWireJson[SamplePage](s"""{"samples":[$rawSample]}"""))
        assert(
          !isValidWireJson[SensorPage](
            s"""{"sensors":[{"name":"hubs/hall/sensors/s1","display_name":"hall","mac":"AA:BB","latest_samples":[$rawSample]}]}"""
          )
        )
      }

      val nonFiniteValues = Vector(Double.NaN, Double.PositiveInfinity, Double.NegativeInfinity)
      nonFiniteValues.foreach { badValue =>
        val rawSampleObj = JSONObject(
          Seq(
            "name" -> JSONString("n"),
            "metric" -> JSONString("mijia_temperature_celsius"),
            "value" -> JSONDouble(badValue),
            "observed_at" -> JSONString("2026-12-02T15:00:00Z"),
            "scrape" -> JSONString("s"),
          )
        )
        val rawPage = JSONObject(Seq("samples" -> JSONArray(IndexedSeq(rawSampleObj))))
        val decoded = SamplePage(
          Seq(SampleRow("n", "mijia_temperature_celsius", badValue, "2026-12-02T15:00:00Z", "s")),
          None,
        )
        assert(!WirePage.isValidDocument(decoded, rawPage))
      }
    }
    test("WirePage.isValidDocument rejects missing latest_samples, non-string next_page_token, coerced fields, and empty names") {
      // Missing or non-array latest_samples
      assert(!isValidWireJson[SensorPage]("""{"sensors":[{"name":"hubs/h/sensors/s","display_name":"s","mac":"m"}]}"""))
      assert(!isValidWireJson[SensorPage]("""{"sensors":[{"name":"hubs/h/sensors/s","display_name":"s","mac":"m","latest_samples":{}}]}"""))
      assert(!isValidWireJson[SensorPage]("""{"sensors":[{"name":"hubs/h/sensors/s","display_name":"s","mac":"m","latest_samples":[null]}]}"""))

      // Non-string next_page_token (Weaver would coerce numbers/booleans to strings)
      val badTokens = Vector("123", "true", "false", "{}", "[]")
      badTokens.foreach { tok =>
        assert(!isValidWireJson[HubPage](s"""{"hubs":[],"next_page_token":$tok}"""))
        assert(!isValidWireJson[SensorPage](s"""{"sensors":[],"next_page_token":$tok}"""))
        assert(!isValidWireJson[SamplePage](s"""{"samples":[],"next_page_token":$tok}"""))
      }

      // Empty resource names on HubRow and SensorRow
      assert(!isValidWireJson[HubPage]("""{"hubs":[{"name":"","metrics_url":"u","create_time":"t","update_time":"t"}]}"""))
      assert(!isValidWireJson[SensorPage]("""{"sensors":[{"name":"","display_name":"s","mac":"m","latest_samples":[]}]}"""))

      // Coerced row fields (numbers/booleans/objects/arrays where JSONString is required)
      assert(!isValidWireJson[HubPage]("""{"hubs":[{"name":123,"metrics_url":"u","create_time":"t","update_time":"t"}]}"""))
      assert(!isValidWireJson[HubPage]("""{"hubs":[{"name":"hubs/h","metrics_url":true,"create_time":"t","update_time":"t"}]}"""))
      assert(!isValidWireJson[HubPage]("""{"hubs":[{"name":"hubs/h","metrics_url":"u","create_time":0,"update_time":"t"}]}"""))
      assert(!isValidWireJson[HubPage]("""{"hubs":[{"name":"hubs/h","metrics_url":"u","create_time":"t","update_time":{}}]}"""))
      assert(!isValidWireJson[SensorPage]("""{"sensors":[{"name":1,"display_name":"s","mac":"m","latest_samples":[]}]}"""))
      assert(!isValidWireJson[SensorPage]("""{"sensors":[{"name":"hubs/h/sensors/s","display_name":false,"mac":"m","latest_samples":[]}]}"""))
      assert(!isValidWireJson[SensorPage]("""{"sensors":[{"name":"hubs/h/sensors/s","display_name":"s","mac":42,"latest_samples":[]}]}"""))
      assert(!isValidWireJson[SamplePage]("""{"samples":[{"name":1,"metric":"m","value":21.5,"observed_at":"t","scrape":"s"}]}"""))
      assert(!isValidWireJson[SamplePage]("""{"samples":[{"name":"n","metric":true,"value":21.5,"observed_at":"t","scrape":"s"}]}"""))
      assert(!isValidWireJson[SamplePage]("""{"samples":[{"name":"n","metric":"m","value":21.5,"observed_at":12345,"scrape":"s"}]}"""))
      assert(!isValidWireJson[SamplePage]("""{"samples":[{"name":"n","metric":"m","value":21.5,"observed_at":"t","scrape":[]}]}"""))
    }
    test("RoomId enforces non-empty names in apply and from") {
      assert(RoomId.from("hubs/hall/sensors/living-room") == Some(RoomId("hubs/hall/sensors/living-room")))
      assert(RoomId.from("") == None)
      assert(RoomId.from(null) == None)
      val emptyErr = intercept[IllegalArgumentException] {
        val _ = RoomId("")
      }
      val nullErr = intercept[IllegalArgumentException] {
        val _ = RoomId(null)
      }
      assert(emptyErr.getMessage.contains("RoomId must be non-empty."))
      assert(nullErr.getMessage.contains("RoomId must be non-empty."))
    }
  }
