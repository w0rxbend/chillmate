package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.ApiFixture
import com.worxbend.chillmate.platform.ProblemShape
import com.worxbend.chillmate.platform.Reply
import com.worxbend.chillmate.platform.ScriptedFetcher
import com.worxbend.chillmate.platform.domain.MetricsUrl
import com.worxbend.chillmate.platform.domain.SampleWindow
import com.worxbend.chillmate.platform.domain.SequenceIds
import com.worxbend.chillmate.platform.parse.PrometheusTextParser
import com.worxbend.chillmate.platform.store.MemoryReadingStore

import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import wvlet.uni.http.ContentType
import wvlet.uni.http.HttpContent
import wvlet.uni.http.HttpStatus
import wvlet.uni.http.Request
import wvlet.uni.http.Response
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
    ApiFixture.assertProblem(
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

    val arrayNestedDuplicate = Request
      .post("http://127.0.0.1/v1/hubs?hub_id=hall")
      .withJsonContent("""{"items":[{"a":1,"a":2}]}""")
    val arrayNestedResult = JsonBodyReader.jsonObject(arrayNestedDuplicate, RequestId)
    ApiFixture.assertProblem(
      arrayNestedResult.left.toOption.getOrElse(fail("Expected array-nested duplicate key rejection.")),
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

  test("JsonBodyReader rejects invalid UTF-8, malformed JSON, non-object roots, and enforces 4096-byte cap") {
    val badUtf8 = Request
      .post("http://127.0.0.1/v1/hubs?hub_id=hall")
      .withContent(HttpContent.bytes(Array[Byte](0xff.toByte, 0xfe.toByte), ContentType.ApplicationJson))
    ApiFixture.assertProblem(
      JsonBodyReader.jsonObject(badUtf8, RequestId).left.toOption.getOrElse(fail("Expected invalid UTF-8 rejection.")),
      ProblemShape(
        400,
        "INVALID_ARGUMENT",
        "invalid-argument",
        "Invalid argument",
        "The request body must be valid UTF-8.",
      ),
      requireNoStore = false,
    )

    val malformed = Request
      .post("http://127.0.0.1/v1/hubs?hub_id=hall")
      .withJsonContent("{not-valid-json")
    ApiFixture.assertProblem(
      JsonBodyReader.jsonObject(malformed, RequestId).left.toOption.getOrElse(fail("Expected malformed JSON rejection.")),
      ProblemShape(
        400,
        "INVALID_ARGUMENT",
        "invalid-argument",
        "Invalid argument",
        "The request body is not valid JSON.",
      ),
      requireNoStore = false,
    )

    Vector("[]", "[1,2,3]").foreach { nonObject =>
      val req = Request.post("http://127.0.0.1/v1/hubs?hub_id=hall").withJsonContent(nonObject)
      ApiFixture.assertProblem(
        JsonBodyReader.jsonObject(req, RequestId).left.toOption.getOrElse(fail(s"Expected non-object rejection for $nonObject.")),
        ProblemShape(
          400,
          "INVALID_ARGUMENT",
          "invalid-argument",
          "Invalid argument",
          "The request body must be a JSON object.",
        ),
        requireNoStore = false,
      )
    }

    Vector("\"hello\"", "42", "true", "null").foreach { scalar =>
      val req = Request.post("http://127.0.0.1/v1/hubs?hub_id=hall").withJsonContent(scalar)
      ApiFixture.assertProblem(
        JsonBodyReader.jsonObject(req, RequestId).left.toOption.getOrElse(fail(s"Expected scalar rejection for $scalar.")),
        ProblemShape(
          400,
          "INVALID_ARGUMENT",
          "invalid-argument",
          "Invalid argument",
          "The request body is not valid JSON.",
        ),
        requireNoStore = false,
      )
    }

    val prefix = """{"pad":""""
    val suffix = """"}"""
    val exactLen = JsonBodyReader.MaxRequestBodyBytes - prefix.length - suffix.length
    val exact4096 = prefix + ("a" * exactLen) + suffix
    assert(exact4096.getBytes(StandardCharsets.UTF_8).length == 4096)
    assert(JsonBodyReader.jsonObject(Request.post("http://127.0.0.1/v1/hubs").withJsonContent(exact4096), RequestId).isRight)

    val over4097 = prefix + ("a" * (exactLen + 1)) + suffix
    assert(over4097.getBytes(StandardCharsets.UTF_8).length == 4097)
    ApiFixture.assertProblem(
      JsonBodyReader
        .jsonObject(Request.post("http://127.0.0.1/v1/hubs").withJsonContent(over4097), RequestId)
        .left
        .toOption
        .getOrElse(fail("Expected 413 for 4097-byte body.")),
      ProblemShape(
        413,
        "PAYLOAD_TOO_LARGE",
        "payload-too-large",
        "Payload too large",
        "The request body must be at most 4096 bytes.",
      ),
      requireNoStore = false,
    )

    // Multi-byte UTF-8 counts encoded bytes (not UTF-16 chars) against the 4096-byte cap.
    val multiByteOver = prefix + ("a" * (exactLen - 1)) + "é" + suffix
    assert(multiByteOver.length == 4096)
    assert(multiByteOver.getBytes(StandardCharsets.UTF_8).length == 4097)
    assert(
      JsonBodyReader
        .jsonObject(Request.post("http://127.0.0.1/v1/hubs").withJsonContent(multiByteOver), RequestId)
        .left
        .toOption
        .map(_.statusCode) == Some(413)
    )
  }

  test("RequestArguments.emptyScrapeBody allows empty or {} and rejects non-empty objects or bad Content-Type") {
    val emptyReq = Request.post("http://127.0.0.1/v1/hubs/hall:scrape")
    assert(RequestArguments.emptyScrapeBody(emptyReq, RequestId) == Right(()))

    val emptyObjReq = Request.post("http://127.0.0.1/v1/hubs/hall:scrape").withJsonContent("{}")
    assert(RequestArguments.emptyScrapeBody(emptyObjReq, RequestId) == Right(()))

    val nonEmptyReq = Request.post("http://127.0.0.1/v1/hubs/hall:scrape").withJsonContent("""{"extra":1}""")
    ApiFixture.assertProblem(
      RequestArguments.emptyScrapeBody(nonEmptyReq, RequestId).left.toOption.getOrElse(fail("Expected non-empty scrape body rejection.")),
      ProblemShape(
        400,
        "INVALID_ARGUMENT",
        "invalid-argument",
        "Invalid argument",
        "The scrape body must be an empty object.",
      ),
      requireNoStore = false,
    )

    val badContentTypeReq = Request
      .post("http://127.0.0.1/v1/hubs/hall:scrape")
      .withTextContent("{}")
      .withContentType(ContentType.TextPlain)
    ApiFixture.assertProblem(
      RequestArguments.emptyScrapeBody(badContentTypeReq, RequestId).left.toOption.getOrElse(fail("Expected 415 on bad Content-Type.")),
      ProblemShape(
        415,
        "UNSUPPORTED_MEDIA_TYPE",
        "unsupported-media-type",
        "Unsupported media type",
        "Content-Type must be application/json.",
      ),
      requireNoStore = false,
    )

    val ids = new SequenceIds
    val server = ApiFixture.platform(
      new MemoryReadingStore(ids),
      ids,
      new PrometheusTextParser(),
      new ScriptedFetcher(Reply.text(ApiFixture.TemperatureLine), Reply.text(ApiFixture.TemperatureLine)),
    )
    assert(server.route(ApiFixture.createHubRequest("http://127.0.0.1", "hall")).statusCode == 201)
    assert(server.route(emptyReq).statusCode == 201)
    assert(server.route(emptyObjReq).statusCode == 201)
    ApiFixture.assertProblem(
      server.route(nonEmptyReq),
      ProblemShape(400, "INVALID_ARGUMENT", "invalid-argument", "Invalid argument", "The scrape body must be an empty object."),
    )
    ApiFixture.assertProblem(
      server.route(badContentTypeReq),
      ProblemShape(415, "UNSUPPORTED_MEDIA_TYPE", "unsupported-media-type", "Unsupported media type", "Content-Type must be application/json."),
    )
  }

  test("createHub and RequestArguments reject missing or invalid hub_id and missing metrics_url") {
    val ids = new SequenceIds
    val server = ApiFixture.platform(new MemoryReadingStore(ids), ids, new PrometheusTextParser(), new ScriptedFetcher())

    val missingHubId = server.route(
      Request.post("http://127.0.0.1/v1/hubs").withJsonContent("""{"metrics_url":"http://127.0.0.1/metrics"}""")
    )
    val missingHubIdBody = ApiFixture.expectProblem(
      missingHubId,
      ProblemShape(400, "INVALID_ARGUMENT", "invalid-argument", "Invalid argument", "hub_id is required."),
    )
    assert(ApiFixture.stringField(ApiFixture.firstFieldError(missingHubIdBody), "parameter") == "hub_id")

    val invalidHubId = server.route(ApiFixture.createHubRequest("http://127.0.0.1", "BAD_ID"))
    val invalidHubIdBody = ApiFixture.expectProblem(
      invalidHubId,
      ProblemShape(
        400,
        "INVALID_ARGUMENT",
        "invalid-argument",
        "Invalid argument",
        "hub_id must match the hub id pattern.",
      ),
    )
    assert(ApiFixture.stringField(ApiFixture.firstFieldError(invalidHubIdBody), "parameter") == "hub_id")

    val missingUrl = server.route(Request.post("http://127.0.0.1/v1/hubs?hub_id=hall").withJsonContent("{}"))
    val missingUrlBody = ApiFixture.expectProblem(
      missingUrl,
      ProblemShape(400, "INVALID_ARGUMENT", "invalid-argument", "Invalid argument", "metrics_url is required."),
    )
    assert(ApiFixture.stringField(ApiFixture.firstFieldError(missingUrlBody), "pointer") == "#/metrics_url")
  }

  test("RequestArguments.sampleWindow rejects malformed interval bounds and accepts equal interval_start == interval_end") {
    val badStart = RequestArguments.sampleWindow(Map("interval_start" -> "not-a-timestamp"), RequestId)
    val badStartBody = ApiFixture.expectProblem(
      badStart.left.toOption.getOrElse(fail("Expected malformed interval_start rejection.")),
      ProblemShape(
        400,
        "INVALID_ARGUMENT",
        "invalid-argument",
        "Invalid argument",
        "interval_start must be an RFC 3339 timestamp.",
      ),
      requireNoStore = false,
    )
    assert(ApiFixture.stringField(ApiFixture.firstFieldError(badStartBody), "parameter") == "interval_start")

    val badEnd = RequestArguments.sampleWindow(Map("interval_end" -> "2026-12-02 15:00:00Z"), RequestId)
    val badEndBody = ApiFixture.expectProblem(
      badEnd.left.toOption.getOrElse(fail("Expected malformed interval_end rejection.")),
      ProblemShape(
        400,
        "INVALID_ARGUMENT",
        "invalid-argument",
        "Invalid argument",
        "interval_end must be an RFC 3339 timestamp.",
      ),
      requireNoStore = false,
    )
    assert(ApiFixture.stringField(ApiFixture.firstFieldError(badEndBody), "parameter") == "interval_end")

    val ts = "2026-12-02T15:00:00Z"
    val equalInstant = Instant.parse(ts)
    assert(
      RequestArguments.sampleWindow(Map("interval_start" -> ts, "interval_end" -> ts), RequestId) ==
        Right(SampleWindow(None, Some(equalInstant), Some(equalInstant)))
    )

    val ids = new SequenceIds
    val server = ApiFixture.platform(
      new MemoryReadingStore(ids),
      ids,
      new PrometheusTextParser(),
      new ScriptedFetcher(Reply.text(ApiFixture.TemperatureLine)),
    )
    assert(server.route(ApiFixture.createHubRequest("http://127.0.0.1", "hall")).statusCode == 201)
    assert(server.route(Request.post("http://127.0.0.1/v1/hubs/hall:scrape")).statusCode == 201)
    val equalWindowResp = server.route(
      Request.get(s"http://127.0.0.1/v1/hubs/hall/sensors/living-room/samples?interval_start=$ts&interval_end=$ts")
    )
    assert(equalWindowResp.statusCode == 200)
    assert(ApiFixture.arrayField(ApiFixture.json(equalWindowResp), "samples").isEmpty)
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

    val duplicateContentType = Request
      .post("http://127.0.0.1/v1/hubs")
      .withTextContent("""{"metrics_url":"http://127.0.0.1/metrics"}""")
      .setHeader("Content-Type", "application/json")
      .addHeader("Content-Type", "application/json")
    assert(JsonBodyReader.jsonObject(duplicateContentType, RequestId).left.toOption.map(_.statusCode) == Some(415))

    val mixedContentType = Request
      .post("http://127.0.0.1/v1/hubs")
      .withJsonContent("""{"metrics_url":"http://127.0.0.1/metrics"}""")
      .addHeader("Content-Type", "application/json")
      .addHeader("Content-Type", "text/plain")
    assert(JsonBodyReader.jsonObject(mixedContentType, RequestId).left.toOption.map(_.statusCode) == Some(415))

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
    assert(
      RequestArguments.maskedMetricsUrl(
        Some(""),
        Seq("metrics_url" -> JSONString("http://127.0.0.1/metrics")),
        RequestId,
      ) == Right(None)
    )
    val invalidEmptyMask = RequestArguments.maskedMetricsUrl(
      Some(""),
      Seq("metrics_url" -> JSONString("https://example.com/other")),
      RequestId,
    )
    val invalidEmptyMaskBody = ApiFixture.expectProblem(
      invalidEmptyMask.left.toOption.getOrElse(fail("Expected invalid metrics_url rejection under empty mask.")),
      ProblemShape(400, "INVALID_ARGUMENT", "invalid-argument", "Invalid argument", MetricsUrlDetail),
      requireNoStore = false,
    )
    assert(ApiFixture.stringField(ApiFixture.firstFieldError(invalidEmptyMaskBody), "pointer") == "#/metrics_url")
  }

  test("listSensors, listSamples, and listScrapes validate stateless query params before parent existence while keeping cursor checks after") {
    val ids = new SequenceIds
    val store = new MemoryReadingStore(ids)
    val server = ApiFixture.platform(store, ids, new PrometheusTextParser(), new ScriptedFetcher())
    val notFound = ProblemShape(404, "NOT_FOUND", "not-found", "Not found", "The resource does not exist.")
    val badPageSize = ProblemShape(
      400,
      "INVALID_ARGUMENT",
      "invalid-argument",
      "Invalid argument",
      "page_size must be an integer greater than or equal to 0.",
    )
    val unknownParam = ProblemShape(
      400,
      "INVALID_ARGUMENT",
      "invalid-argument",
      "Invalid argument",
      "Unknown query parameter bogus.",
    )

    // Missing hub: stateless query errors return 400 before 404.
    ApiFixture.assertProblem(server.route(Request.get("http://127.0.0.1/v1/hubs/missing/sensors?page_size=-1")), badPageSize)
    ApiFixture.assertProblem(server.route(Request.get("http://127.0.0.1/v1/hubs/missing/sensors?bogus=1")), unknownParam)
    ApiFixture.assertProblem(server.route(Request.get("http://127.0.0.1/v1/hubs/missing/scrapes?page_size=-1")), badPageSize)
    ApiFixture.assertProblem(server.route(Request.get("http://127.0.0.1/v1/hubs/missing/scrapes?bogus=1")), unknownParam)
    ApiFixture.assertProblem(
      server.route(Request.get("http://127.0.0.1/v1/hubs/missing/sensors/living-room/samples?page_size=-1")),
      badPageSize,
    )
    ApiFixture.assertProblem(
      server.route(Request.get("http://127.0.0.1/v1/hubs/missing/sensors/living-room/samples?bogus=1")),
      unknownParam,
    )
    ApiFixture.assertProblem(
      server.route(
        Request.get(
          "http://127.0.0.1/v1/hubs/missing/sensors/living-room/samples?interval_start=2026-12-02T16:00:00Z&interval_end=2026-12-02T15:00:00Z"
        )
      ),
      ProblemShape(
        400,
        "INVALID_ARGUMENT",
        "invalid-argument",
        "Invalid argument",
        "interval_end must be later than interval_start.",
      ),
    )

    // Missing hub/sensor with valid stateless params and an invalid page_token still returns 404 (cursor check stays after parent check).
    ApiFixture.assertProblem(server.route(Request.get("http://127.0.0.1/v1/hubs/missing/sensors?page_token=bad!token")), notFound)
    ApiFixture.assertProblem(server.route(Request.get("http://127.0.0.1/v1/hubs/missing/scrapes?page_token=bad!token")), notFound)
    ApiFixture.assertProblem(
      server.route(Request.get("http://127.0.0.1/v1/hubs/missing/sensors/living-room/samples?page_token=bad!token")),
      notFound,
    )

    assert(server.route(ApiFixture.createHubRequest("http://127.0.0.1", "hall")).statusCode == 201)
    ApiFixture.assertProblem(
      server.route(Request.get("http://127.0.0.1/v1/hubs/hall/sensors/missing/samples?interval_start=not-a-time")),
      ProblemShape(
        400,
        "INVALID_ARGUMENT",
        "invalid-argument",
        "Invalid argument",
        "interval_start must be an RFC 3339 timestamp.",
      ),
    )
    ApiFixture.assertProblem(
      server.route(Request.get("http://127.0.0.1/v1/hubs/hall/sensors/missing/samples?page_token=bad!token")),
      notFound,
    )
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
      null,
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

  test("WireJson.number avoids 2^63 saturation to Long.MaxValue while preserving Long.MinValue and rejecting non-finite doubles") {
    assert(WireJson.number(87.0) == JSONLong(87L))
    assert(WireJson.number(-70.0) == JSONLong(-70L))
    assert(WireJson.number(23.4) == JSONDouble(23.4))
    assert(WireJson.number(Long.MinValue.toDouble) == JSONLong(Long.MinValue))
    assert(WireJson.number(math.nextDown(Long.MaxValue.toDouble)) == JSONLong(9223372036854774784L))
    assert(WireJson.number(Long.MaxValue.toDouble) == JSONDouble(Long.MaxValue.toDouble))
    assert(WireJson.number(math.nextDown(Long.MinValue.toDouble)) == JSONDouble(math.nextDown(Long.MinValue.toDouble)))

    Vector(Double.NaN, Double.PositiveInfinity, Double.NegativeInfinity).foreach { nonFinite =>
      val err = intercept[IllegalArgumentException](WireJson.number(nonFinite))
      assert(err.getMessage.contains("Sample value must be finite."))
    }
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

  test("ContentTypes enforces single-header multiplicity and falls back to contentType on requests and responses") {
    val reqHeader = Request.post("http://127.0.0.1/v1/hubs").setHeader("Content-Type", "application/json")
    assert(ContentTypes.of(reqHeader) == Some("application/json"))

    val reqFallback = Request
      .post("http://127.0.0.1/v1/hubs")
      .withContent(HttpContent.bytes(ApiFixture.bytes("{}"), ContentType("application/json")))
    assert(reqFallback.headerValues("Content-Type").isEmpty)
    assert(ContentTypes.of(reqFallback) == Some("application/json"))

    val reqMulti = reqHeader.addHeader("Content-Type", "text/plain")
    assert(ContentTypes.of(reqMulti).isEmpty)

    val reqEmpty = Request.get("http://127.0.0.1/v1/hubs")
    assert(ContentTypes.of(reqEmpty).isEmpty)

    val respHeader = Response.ok.setHeader("Content-Type", "application/problem+json")
    assert(ContentTypes.of(respHeader) == Some("application/problem+json"))
    assert(Problems.isProblem(respHeader))

    val respFallback = Response(HttpStatus.BadRequest_400)
      .withContent(HttpContent.bytes(ApiFixture.bytes("{}"), ContentType("application/problem+json")))
    assert(respFallback.headerValues("Content-Type").isEmpty)
    assert(ContentTypes.of(respFallback) == Some("application/problem+json"))
    assert(Problems.isProblem(respFallback))

    val respMulti = Response.ok
      .addHeader("Content-Type", "application/problem+json")
      .addHeader("Content-Type", "application/json")
    assert(ContentTypes.of(respMulti).isEmpty)
    assert(!Problems.isProblem(respMulti))
    assert(Idempotency.snapshot("123e4567-e89b-12d3-a456-426614174001", respMulti).contentType.isEmpty)
  }

  test("RequestArguments.maskedMetricsUrl validates update_mask before fields and handles all mask modes") {
    val validFields = Seq("metrics_url" -> JSONString("http://127.0.0.1/metrics"))
    val badFields = Seq("metrics_url" -> JSONLong(99L))

    // Invalid update_mask takes precedence even when metrics_url is missing or non-string.
    Vector(Seq.empty, badFields, validFields).foreach { fields =>
      val badMask = RequestArguments.maskedMetricsUrl(Some("other"), fields, RequestId)
      val body = ApiFixture.expectProblem(
        badMask.left.toOption.getOrElse(fail("Expected invalid update_mask rejection.")),
        ProblemShape(
          400,
          "INVALID_ARGUMENT",
          "invalid-argument",
          "Invalid argument",
          "update_mask must be empty, *, or metrics_url.",
        ),
        requireNoStore = false,
      )
      assert(ApiFixture.stringField(ApiFixture.firstFieldError(body), "parameter") == "update_mask")
    }

    val requiredValid: Either[Response, MetricsUrl] = RequestArguments.requiredMetricsUrl(validFields, RequestId)
    assert(requiredValid == Right(MetricsUrl.trusted("http://127.0.0.1/metrics")))

    val maskedOmitted: Either[Response, Option[MetricsUrl]] = RequestArguments.maskedMetricsUrl(None, validFields, RequestId)
    assert(maskedOmitted == Right(Some("http://127.0.0.1/metrics")))
    assert(RequestArguments.maskedMetricsUrl(Some("*"), validFields, RequestId) == Right(Some("http://127.0.0.1/metrics")))
    assert(
      RequestArguments.maskedMetricsUrl(Some("metrics_url"), validFields, RequestId) ==
        Right(Some("http://127.0.0.1/metrics"))
    )

    Vector(Some("*"), Some("metrics_url")).foreach { mask =>
      val missing = RequestArguments.maskedMetricsUrl(mask, Seq.empty, RequestId)
      val body = ApiFixture.expectProblem(
        missing.left.toOption.getOrElse(fail(s"Expected missing metrics_url rejection for mask $mask.")),
        ProblemShape(400, "INVALID_ARGUMENT", "invalid-argument", "Invalid argument", "metrics_url is required."),
        requireNoStore = false,
      )
      assert(ApiFixture.stringField(ApiFixture.firstFieldError(body), "pointer") == "#/metrics_url")
    }
  }

  test("JsonBodyReader reads StreamContent in a single bounded pass and closes on normal and overflow paths") {
    final class TrackingStream(bytes: Array[Byte]) extends FilterInputStream(new ByteArrayInputStream(bytes)):
      val bytesRead = new AtomicInteger(0)
      val closed = new AtomicBoolean(false)

      override def read(): Int =
        val next = super.read()
        if next >= 0 then
          val _ = bytesRead.incrementAndGet()
        next

      override def read(buffer: Array[Byte], off: Int, len: Int): Int =
        val count = super.read(buffer, off, len)
        if count > 0 then
          val _ = bytesRead.addAndGet(count)
        count

      override def close(): Unit =
        closed.set(true)
        super.close()

    // Valid StreamContent via jsonObjectOrEmpty is read once and closed.
    val validStream = new TrackingStream("""{"metrics_url":"http://127.0.0.1/metrics"}""".getBytes(StandardCharsets.UTF_8))
    val validReq = Request
      .post("http://127.0.0.1/v1/hubs?hub_id=hall")
      .withContent(HttpContent.stream(validStream, -1L, Some(ContentType.ApplicationJson)))
    val parsed = JsonBodyReader.jsonObjectOrEmpty(validReq, RequestId)
    assert(parsed.isRight)
    assert(validStream.closed.get())
    assert(validStream.bytesRead.get() == """{"metrics_url":"http://127.0.0.1/metrics"}""".length)

    // Empty StreamContent via jsonObjectOrEmpty returns empty fields and closes stream.
    val emptyStream = new TrackingStream(Array.emptyByteArray)
    val emptyReq = Request
      .post("http://127.0.0.1/v1/hubs/hall:scrape")
      .withContent(HttpContent.stream(emptyStream, 0L, None))
    assert(JsonBodyReader.jsonObjectOrEmpty(emptyReq, RequestId) == Right(Seq.empty))
    assert(emptyStream.closed.get())

    // Declared length > MaxRequestBodyBytes short-circuits without reading any bytes and closes stream.
    val declaredOver = new TrackingStream(Array.fill[Byte](8192)('a'.toByte))
    val declaredOverReq = Request
      .post("http://127.0.0.1/v1/hubs?hub_id=hall")
      .withContent(HttpContent.stream(declaredOver, 8192L, Some(ContentType.ApplicationJson)))
    assert(JsonBodyReader.jsonObject(declaredOverReq, RequestId).left.toOption.map(_.statusCode) == Some(413))
    assert(declaredOver.bytesRead.get() == 0)
    assert(declaredOver.closed.get())

    // Unknown length StreamContent stops at MaxRequestBodyBytes + 1 bytes and closes stream.
    val hugePayload = Array.fill[Byte](16_384)('x'.toByte)
    val unknownOver = new TrackingStream(hugePayload)
    val unknownOverReq = Request
      .post("http://127.0.0.1/v1/hubs/hall:scrape")
      .withContent(HttpContent.stream(unknownOver, -1L, Some(ContentType.ApplicationJson)))
    assert(JsonBodyReader.jsonObjectOrEmpty(unknownOverReq, RequestId).left.toOption.map(_.statusCode) == Some(413))
    assert(unknownOver.bytesRead.get() == JsonBodyReader.MaxRequestBodyBytes + 1)
    assert(unknownOver.closed.get())
  }

  test("empty-body :scrape allows omitted or JSON Content-Type and rejects non-JSON or duplicate Content-Type") {
    val scrapeUrl = "http://127.0.0.1/v1/hubs/hall:scrape"
    val omittedCt = Request.post(scrapeUrl)
    val jsonCt = Request.post(scrapeUrl).setHeader("Content-Type", "application/json")
    val jsonUtf8Ct = Request.post(scrapeUrl).setHeader("Content-Type", "application/json; charset=utf-8")
    val formCt = Request.post(scrapeUrl).setHeader("Content-Type", "application/x-www-form-urlencoded")
    val textCt = Request.post(scrapeUrl).setHeader("Content-Type", "text/plain")
    val dupJsonCt = Request
      .post(scrapeUrl)
      .setHeader("Content-Type", "application/json")
      .addHeader("Content-Type", "application/json")
    val dupMixedCt = Request
      .post(scrapeUrl)
      .setHeader("Content-Type", "application/json")
      .addHeader("Content-Type", "text/plain")

    val unsupportedMedia = ProblemShape(
      415,
      "UNSUPPORTED_MEDIA_TYPE",
      "unsupported-media-type",
      "Unsupported media type",
      "Content-Type must be application/json.",
    )

    Vector(omittedCt, jsonCt, jsonUtf8Ct).foreach { req =>
      assert(JsonBodyReader.jsonObjectOrEmpty(req, RequestId) == Right(Seq.empty))
      assert(RequestArguments.emptyScrapeBody(req, RequestId) == Right(()))
    }

    Vector(formCt, textCt, dupJsonCt, dupMixedCt).foreach { req =>
      ApiFixture.assertProblem(
        JsonBodyReader.jsonObjectOrEmpty(req, RequestId).left.toOption.getOrElse(fail("Expected 415 on empty body.")),
        unsupportedMedia,
        requireNoStore = false,
      )
      ApiFixture.assertProblem(
        RequestArguments.emptyScrapeBody(req, RequestId).left.toOption.getOrElse(fail("Expected 415 on scrape body.")),
        unsupportedMedia,
        requireNoStore = false,
      )
    }

    val ids = new SequenceIds
    val server = ApiFixture.platform(
      new MemoryReadingStore(ids),
      ids,
      new PrometheusTextParser(),
      new ScriptedFetcher(
        Reply.text(ApiFixture.TemperatureLine),
        Reply.text(ApiFixture.TemperatureLine),
        Reply.text(ApiFixture.TemperatureLine),
      ),
    )
    assert(server.route(ApiFixture.createHubRequest("http://127.0.0.1", "hall")).statusCode == 201)
    assert(server.route(omittedCt).statusCode == 201)
    assert(server.route(jsonCt).statusCode == 201)
    assert(server.route(jsonUtf8Ct).statusCode == 201)
    ApiFixture.assertProblem(server.route(formCt), unsupportedMedia)
    ApiFixture.assertProblem(server.route(textCt), unsupportedMedia)
    ApiFixture.assertProblem(server.route(dupJsonCt), unsupportedMedia)
    ApiFixture.assertProblem(server.route(dupMixedCt), unsupportedMedia)
  }

  test("JsonBodyReader handles deeply nested JSON payloads within 4096-byte cap without overflowing stack") {
    val depth = 2000
    val nestedValid = """{"a":""" + ("[" * depth) + ("]" * depth) + "}"
    assert(nestedValid.getBytes(StandardCharsets.UTF_8).length <= JsonBodyReader.MaxRequestBodyBytes)
    val validReq = Request.post("http://127.0.0.1/v1/hubs?hub_id=hall").withJsonContent(nestedValid)
    assert(JsonBodyReader.jsonObject(validReq, RequestId).isRight)

    val dupDepth = 1990
    val nestedDup = """{"a":""" + ("[" * dupDepth) + """{"x":1,"x":2}""" + ("]" * dupDepth) + "}"
    assert(nestedDup.getBytes(StandardCharsets.UTF_8).length <= JsonBodyReader.MaxRequestBodyBytes)
    val dupReq = Request.post("http://127.0.0.1/v1/hubs?hub_id=hall").withJsonContent(nestedDup)
    ApiFixture.assertProblem(
      JsonBodyReader.jsonObject(dupReq, RequestId).left.toOption.getOrElse(fail("Expected deeply nested duplicate key rejection.")),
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
