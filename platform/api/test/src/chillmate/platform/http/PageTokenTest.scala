package chillmate.platform.http

import chillmate.platform.ApiFixture
import chillmate.platform.Loopback
import chillmate.platform.ScriptedFetcher
import chillmate.platform.domain.SequenceIds
import chillmate.platform.scrape.FetchAttempt
import chillmate.platform.store.MemoryReadingStore

import wvlet.uni.control.Control
import wvlet.uni.http.Request
import wvlet.uni.json.JSON
import wvlet.uni.test.UniTest

class PageTokenTest extends UniTest:
  test("sameTimestampIsNotSkipped") {
    val line = ApiFixture.TemperatureLine
    val fetcher = new ScriptedFetcher(
      FetchAttempt.Loaded(200, "text/plain", ApiFixture.bytes(line)),
      FetchAttempt.Loaded(200, "text/plain", ApiFixture.bytes(line))
    )
    val ids = new SequenceIds
    Control.withResource(Loopback.open(new MemoryReadingStore(ids), fetcher, ApiFixture.clock, ids)) { loop =>
      assert(create(loop, "hall", "http://127.0.0.1/metrics").statusCode == 201)
      assert(loop.send(Request.post(loop.url("/v1/hubs/hall:scrape"))).statusCode == 201)
      Thread.sleep(1100)
      assert(loop.send(Request.post(loop.url("/v1/hubs/hall:scrape"))).statusCode == 201)
      val first = ApiFixture.json(
        loop.send(Request.get(loop.url("/v1/hubs/hall/sensors/living-room/samples?page_size=1")))
      )
      val firstRows = ApiFixture.arrayField(first, "samples")
      assert(firstRows.length == 1)
      val token = ApiFixture.stringField(first, "next_page_token")
      assert(token.nonEmpty)
      val second = ApiFixture.json(
        loop.send(
          Request.get(loop.url(s"/v1/hubs/hall/sensors/living-room/samples?page_size=1&page_token=$token"))
        )
      )
      val secondRows = ApiFixture.arrayField(second, "samples")
      assert(secondRows.length == 1)
      assert(second.get("next_page_token").isEmpty)
      val names = (firstRows ++ secondRows).map(sampleName)
      assert(names.distinct.length == 2)
      assert(names.forall(_.contains("/samples/")))
    }
  }

  test("defaultPageSize") {
    val ids = new SequenceIds
    Control.withResource(Loopback.open(new MemoryReadingStore(ids), new chillmate.platform.QuietFetcher(), ApiFixture.clock, ids)) {
      loop =>
        (0 to 50).foreach { index =>
          val id = f"h$index%03d"
          assert(create(loop, id, "http://127.0.0.1/metrics").statusCode == 201)
        }
        val omitted = ApiFixture.json(loop.send(Request.get(loop.url("/v1/hubs"))))
        assert(ApiFixture.arrayField(omitted, "hubs").length == 50)
        assert(ApiFixture.stringField(omitted, "next_page_token").nonEmpty)
        val zero = ApiFixture.json(loop.send(Request.get(loop.url("/v1/hubs?page_size=0"))))
        assert(ApiFixture.arrayField(zero, "hubs").length == 50)
        assert(ApiFixture.stringField(zero, "next_page_token").nonEmpty)
        val negative = loop.send(Request.get(loop.url("/v1/hubs?page_size=-1")))
        val body = ApiFixture.expectProblem(
          negative,
          400,
          "INVALID_ARGUMENT",
          "invalid-argument",
          "Invalid argument",
          "page_size must be an integer greater than or equal to 0."
        )
        val error = field(body)
        assert(ApiFixture.stringField(error, "parameter") == "page_size")
        assert(ApiFixture.stringField(error, "code") == "INVALID_ARGUMENT")
    }
  }

  private def create(loop: Loopback, id: String, metricsUrl: String): wvlet.uni.http.Response =
    loop.send(
      Request
        .post(loop.url(s"/v1/hubs?hub_id=$id"))
        .withJsonContent(s"""{"metrics_url":"$metricsUrl"}""")
    )

  private def sampleName(value: JSON.JSONValue): String =
    value match
      case obj: JSON.JSONObject => ApiFixture.stringField(obj, "name")
      case _                    => throw IllegalStateException("A sample row is not an object.")

  private def field(body: JSON.JSONObject): JSON.JSONObject =
    ApiFixture.arrayField(body, "errors").head match
      case obj: JSON.JSONObject => obj
      case _                    => throw IllegalStateException("The error entry is not an object.")
