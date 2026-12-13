package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.ApiFixture
import com.worxbend.chillmate.platform.ProblemShape
import com.worxbend.chillmate.platform.Reply
import com.worxbend.chillmate.platform.ScriptedFetcher
import com.worxbend.chillmate.platform.domain.SampleWindow
import com.worxbend.chillmate.platform.domain.SequenceIds
import com.worxbend.chillmate.platform.parse.PrometheusTextParser
import com.worxbend.chillmate.platform.store.MemoryReadingStore

import java.time.Instant
import wvlet.uni.http.Request
import wvlet.uni.json.JSON.JSONBoolean
import wvlet.uni.json.JSON.JSONDouble
import wvlet.uni.json.JSON.JSONLong
import wvlet.uni.json.JSON.JSONNull
import wvlet.uni.json.JSON.JSONObject
import wvlet.uni.json.JSON.JSONString
import wvlet.uni.test.UniTest

class HttpValidationTest extends UniTest:
  private val RequestId = "val-test"
  private val MetricsUrlDetail = "metrics_url must be an http URL with path /metrics and no userinfo."

  test("JsonBodyReader rejects duplicate object keys") {
    val topDuplicate = Request
      .post("http://127.0.0.1/v1/hubs?hub_id=hall")
      .withJsonContent("""{"metrics_url":"http://127.0.0.1/metrics","metrics_url":"http://127.0.0.2/metrics"}""")
    val topResult = JsonBodyReader.jsonObject(topDuplicate, RequestId)
    val topBody = ApiFixture.expectProblem(
      topResult.left.toOption.getOrElse(fail("Expected duplicate key rejection.")),
      ProblemShape(400, "INVALID_ARGUMENT", "invalid-argument", "Invalid argument", "Duplicate field."),
      requireNoStore = false,
    )
    assert(ApiFixture.stringField(ApiFixture.firstFieldError(topBody), "pointer") == "#/metrics_url")

    val nestedDuplicate = Request
      .post("http://127.0.0.1/v1/hubs?hub_id=hall")
      .withJsonContent("""{"nested":{"a":1,"a":2}}""")
    val nestedResult = JsonBodyReader.jsonObject(nestedDuplicate, RequestId)
    ApiFixture.expectProblem(
      nestedResult.left.toOption.getOrElse(fail("Expected nested duplicate key rejection.")),
      ProblemShape(
        400,
        "INVALID_ARGUMENT",
        "invalid-argument",
        "Invalid argument",
        "The request body must not contain duplicate keys.",
      ),
      requireNoStore = false,
    )
  }

  test("JsonBodyReader distinguishes missing vs invalid vs text fields and keeps stringField intact") {
    val missing = Seq.empty[(String, wvlet.uni.json.JSON.JSONValue)]
    val invalid = Seq("metrics_url" -> JSONLong(42L))
    val text = Seq("metrics_url" -> JSONString("http://127.0.0.1/metrics"))

    assert(JsonBodyReader.stringFieldValue(missing, "metrics_url") == JsonBodyReader.FieldValue.Missing)
    assert(JsonBodyReader.stringFieldValue(invalid, "metrics_url") == JsonBodyReader.FieldValue.Invalid)
    assert(
      JsonBodyReader.stringFieldValue(text, "metrics_url") ==
        JsonBodyReader.FieldValue.Text("http://127.0.0.1/metrics")
    )

    assert(JsonBodyReader.stringField(missing, "metrics_url").isEmpty)
    assert(JsonBodyReader.stringField(invalid, "metrics_url").isEmpty)
    assert(JsonBodyReader.stringField(text, "metrics_url") == Some("http://127.0.0.1/metrics"))
  }

  test("JsonBodyReader validates Content-Type with strict semicolon splitting and escapes RFC 6901 pointers") {
    val okUpper = Request
      .post("http://127.0.0.1/v1/hubs")
      .withTextContent("""{"metrics_url":"http://127.0.0.1/metrics"}""")
      .setHeader("Content-Type", "APPLICATION/JSON; CHARSET=UTF-8")
    assert(JsonBodyReader.jsonObject(okUpper, RequestId).isRight)

    val trailingSemi = Request
      .post("http://127.0.0.1/v1/hubs")
      .withTextContent("""{"metrics_url":"http://127.0.0.1/metrics"}""")
      .setHeader("Content-Type", "application/json;")
    assert(JsonBodyReader.jsonObject(trailingSemi, RequestId).left.toOption.map(_.statusCode) == Some(415))

    val unknown = JsonBodyReader.rejectUnknown(Seq("a/b~c" -> JSONString("v")), Set("metrics_url"), RequestId)
    val body = ApiFixture.expectProblem(
      unknown.left.toOption.getOrElse(fail("Expected unknown field rejection.")),
      ProblemShape(400, "INVALID_ARGUMENT", "invalid-argument", "Invalid argument", "Unknown field."),
      requireNoStore = false,
    )
    assert(ApiFixture.stringField(ApiFixture.firstFieldError(body), "pointer") == "#/a~1b~0c")
  }

  test("RequestArguments rejects present non-string metrics_url while keeping omitted unmasked PATCH as no-op") {
    val nonStringCases = Seq(
      Seq("metrics_url" -> JSONLong(123L)),
      Seq("metrics_url" -> JSONNull()),
      Seq("metrics_url" -> JSONBoolean(true)),
    )
    nonStringCases.foreach { fields =>
      val required = RequestArguments.requiredMetricsUrl(fields, RequestId)
      val requiredBody = ApiFixture.expectProblem(
        required.left.toOption.getOrElse(fail("Expected requiredMetricsUrl rejection.")),
        ProblemShape(400, "INVALID_ARGUMENT", "invalid-argument", "Invalid argument", MetricsUrlDetail),
        requireNoStore = false,
      )
      assert(ApiFixture.stringField(ApiFixture.firstFieldError(requiredBody), "pointer") == "#/metrics_url")

      val unmasked = RequestArguments.maskedMetricsUrl(None, fields, RequestId)
      val unmaskedBody = ApiFixture.expectProblem(
        unmasked.left.toOption.getOrElse(fail("Expected maskedMetricsUrl rejection.")),
        ProblemShape(400, "INVALID_ARGUMENT", "invalid-argument", "Invalid argument", MetricsUrlDetail),
        requireNoStore = false,
      )
      assert(ApiFixture.stringField(ApiFixture.firstFieldError(unmaskedBody), "pointer") == "#/metrics_url")

      val emptyMask = RequestArguments.maskedMetricsUrl(Some(""), fields, RequestId)
      assert(emptyMask.left.toOption.map(_.statusCode) == Some(400))

      val explicitMask = RequestArguments.maskedMetricsUrl(Some("metrics_url"), fields, RequestId)
      assert(explicitMask.left.toOption.map(_.statusCode) == Some(400))
    }

    assert(RequestArguments.maskedMetricsUrl(None, Seq.empty, RequestId) == Right(None))
    assert(RequestArguments.maskedMetricsUrl(Some(""), Seq.empty, RequestId) == Right(None))
  }

  test("RequestArguments.sampleWindow rejects NUL bytes in metric while allowing unknown metrics without NUL") {
    val bad = RequestArguments.sampleWindow(Map("metric" -> "temp\u0000evil"), RequestId)
    val body = ApiFixture.expectProblem(
      bad.left.toOption.getOrElse(fail("Expected NUL metric rejection.")),
      ProblemShape(
        400,
        "INVALID_ARGUMENT",
        "invalid-argument",
        "Invalid argument",
        "metric must not contain NUL characters.",
      ),
      requireNoStore = false,
    )
    assert(ApiFixture.stringField(ApiFixture.firstFieldError(body), "parameter") == "metric")

    assert(
      RequestArguments.sampleWindow(Map("metric" -> "custom_unknown_metric"), RequestId) ==
        Right(SampleWindow(Some("custom_unknown_metric"), None, None))
    )
  }

  test("TimeText enforces strict RFC 3339 syntax and rejects leap seconds and non-RFC ISO variants") {
    val base = Instant.parse("2026-12-02T15:00:00Z")
    assert(TimeText.write(base) == "2026-12-02T15:00:00Z")
    assert(TimeText.read("2026-12-02T15:00:00Z") == Some(base))
    assert(TimeText.read("2026-12-02T17:30:00+02:30") == Some(base))
    assert(TimeText.read("2026-12-02T10:00:00-05:00") == Some(base))
    assert(TimeText.read("2026-12-02T15:00:00.123456789Z") == Some(Instant.parse("2026-12-02T15:00:00.123456789Z")))

    val invalid = Seq(
      "2026-12-02T15:00Z",
      "2026-12-02t15:00:00Z",
      "2026-12-02T15:00:00z",
      "2026-12-02 15:00:00Z",
      "+10000-01-01T00:00:00Z",
      "2026-12-02T15:00:00+01:00:30",
      "2026-12-02T15:00:00+25:00",
      "2026-12-02T15:00:00+00:60",
      "2026-12-02T15:00:00.1234567890Z",
      "2026-12-02T23:59:60Z",
      "2026-02-30T15:00:00Z",
    )
    invalid.foreach(raw => assert(TimeText.read(raw).isEmpty))
  }

  test("WireJson.number avoids 2^63 saturation to Long.MaxValue while preserving Long.MinValue") {
    assert(WireJson.number(87.0) == JSONLong(87L))
    assert(WireJson.number(-70.0) == JSONLong(-70L))
    assert(WireJson.number(23.4) == JSONDouble(23.4))
    assert(WireJson.number(Long.MinValue.toDouble) == JSONLong(Long.MinValue))
    assert(WireJson.number(math.nextDown(Long.MaxValue.toDouble)) == JSONLong(9223372036854774784L))
    assert(WireJson.number(Long.MaxValue.toDouble) == JSONDouble(Long.MaxValue.toDouble))
    assert(WireJson.number(math.nextDown(Long.MinValue.toDouble)) == JSONDouble(math.nextDown(Long.MinValue.toDouble)))
  }

  test("PlatformServer rejects unknown query parameters on getHub, getSensor, getSample, and getScrape") {
    val ids = new SequenceIds
    val store = new MemoryReadingStore(ids)
    val fetcher = new ScriptedFetcher(Reply.text(ApiFixture.TemperatureLine))
    val server = ApiFixture.platform(store, ids, new PrometheusTextParser(), fetcher)

    assert(server.route(ApiFixture.createHubRequest("http://127.0.0.1", "hall")).statusCode == 201)
    val scrape = server.route(Request.post("http://127.0.0.1/v1/hubs/hall:scrape"))
    assert(scrape.statusCode == 201)
    val scrapePath = scrape.header("Location").getOrElse(fail("Missing Location header."))
    val samplesBody = ApiFixture.json(server.route(Request.get("http://127.0.0.1/v1/hubs/hall/sensors/living-room/samples")))
    val sampleName = ApiFixture.arrayField(samplesBody, "samples").head match
      case obj: JSONObject => ApiFixture.stringField(obj, "name")
      case _               => fail("Expected sample object.")
    val samplePath = s"/v1/$sampleName"

    val paths = Seq(
      "/v1/hubs/hall",
      "/v1/hubs/hall/sensors/living-room",
      samplePath,
      scrapePath,
    )
    paths.foreach { path =>
      assert(server.route(Request.get(s"http://127.0.0.1$path")).statusCode == 200)
      val rejected = server.route(Request.get(s"http://127.0.0.1$path?unexpected=1"))
      val body = ApiFixture.expectProblem(
        rejected,
        ProblemShape(400, "INVALID_ARGUMENT", "invalid-argument", "Invalid argument", "Unknown query parameter unexpected."),
      )
      assert(ApiFixture.stringField(ApiFixture.firstFieldError(body), "parameter") == "unexpected")
    }

    val nonStringPatch = server.route(
      Request
        .patch("http://127.0.0.1/v1/hubs/hall")
        .withJsonContent("""{"metrics_url":123}""")
    )
    val nonStringPatchBody = ApiFixture.expectProblem(
      nonStringPatch,
      ProblemShape(400, "INVALID_ARGUMENT", "invalid-argument", "Invalid argument", MetricsUrlDetail),
    )
    assert(ApiFixture.stringField(ApiFixture.firstFieldError(nonStringPatchBody), "pointer") == "#/metrics_url")

    val duplicateCreate = server.route(
      Request
        .post("http://127.0.0.1/v1/hubs?hub_id=dup-hub")
        .withJsonContent("""{"metrics_url":"http://127.0.0.1/metrics","metrics_url":"http://127.0.0.2/metrics"}""")
    )
    val duplicateCreateBody = ApiFixture.expectProblem(
      duplicateCreate,
      ProblemShape(400, "INVALID_ARGUMENT", "invalid-argument", "Invalid argument", "Duplicate field."),
    )
    assert(ApiFixture.stringField(ApiFixture.firstFieldError(duplicateCreateBody), "pointer") == "#/metrics_url")

    val duplicatePatch = server.route(
      Request
        .patch("http://127.0.0.1/v1/hubs/hall?update_mask=metrics_url")
        .withJsonContent("""{"metrics_url":"http://127.0.0.1/metrics","metrics_url":"http://127.0.0.2/metrics"}""")
    )
    val duplicatePatchBody = ApiFixture.expectProblem(
      duplicatePatch,
      ProblemShape(400, "INVALID_ARGUMENT", "invalid-argument", "Invalid argument", "Duplicate field."),
    )
    assert(ApiFixture.stringField(ApiFixture.firstFieldError(duplicatePatchBody), "pointer") == "#/metrics_url")

    val noopPatch = server.route(
      Request
        .patch("http://127.0.0.1/v1/hubs/hall")
        .withJsonContent("""{}""")
    )
    assert(noopPatch.statusCode == 200)

    val nulMetric = server.route(
      Request.get("http://127.0.0.1/v1/hubs/hall/sensors/living-room/samples?metric=temp%00bad")
    )
    ApiFixture.expectProblem(
      nulMetric,
      ProblemShape(
        400,
        "INVALID_ARGUMENT",
        "invalid-argument",
        "Invalid argument",
        "metric must not contain NUL characters.",
      ),
    )
  }
