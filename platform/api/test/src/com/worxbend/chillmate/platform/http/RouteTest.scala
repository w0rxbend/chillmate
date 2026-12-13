package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.ApiFixture
import com.worxbend.chillmate.platform.Loopback
import com.worxbend.chillmate.platform.MutableClock
import com.worxbend.chillmate.platform.ProblemShape
import com.worxbend.chillmate.platform.QuietFetcher
import com.worxbend.chillmate.platform.Reply
import com.worxbend.chillmate.platform.ScriptedFetcher
import com.worxbend.chillmate.platform.domain.HubId
import com.worxbend.chillmate.platform.domain.IdPattern
import com.worxbend.chillmate.platform.domain.ResourceId
import com.worxbend.chillmate.platform.domain.SensorId
import com.worxbend.chillmate.platform.domain.SequenceIds
import com.worxbend.chillmate.platform.parse.PrometheusTextParser
import com.worxbend.chillmate.platform.store.MemoryReadingStore

import wvlet.uni.control.Control
import wvlet.uni.http.HttpMethod
import wvlet.uni.http.HttpMultiMap
import wvlet.uni.http.Request
import wvlet.uni.json.JSON
import wvlet.uni.test.UniTest

class RouteTest extends UniTest:
  private val NotFound =
    ProblemShape(404, "NOT_FOUND", "not-found", "Not found", "The resource does not exist.")

  test("methodNotAllowed") {
    Control.withResource(Loopback.open(new QuietFetcher())) { loop =>
      val response = loop.send(Request.post(loop.url("/v1/hubs/hall")))
      ApiFixture.assertProblem(
        response,
        ProblemShape(
          405,
          "METHOD_NOT_ALLOWED",
          "method-not-allowed",
          "Method not allowed",
          "This method is not allowed on this path.",
        ),
      )
      assert(response.header("Allow") == Some("GET, PATCH, DELETE"))
    }
  }

  test("a plain colon reaches the scrape route") {
    Control.withResource(Loopback.open(new ScriptedFetcher(Reply.status(404)))) { loop =>
      assert(ApiFixture.createHub(loop, "hall").statusCode == 201)
      val plain = loop.send(Request.post(loop.url("/v1/hubs/hall:scrape")))
      assert(plain.statusCode == 201)
      assert(plain.header("Location").exists(_.startsWith("/v1/hubs/hall/scrapes/")))
    }
  }

  test("an encoded colon reaches the scrape route") {
    Control.withResource(Loopback.open(new ScriptedFetcher(Reply.status(404)))) { loop =>
      assert(ApiFixture.createHub(loop, "hall").statusCode == 201)
      val encoded = loop.send(Request.post(loop.url("/v1/hubs/hall%3Ascrape")))
      assert(encoded.statusCode == 201)
    }
  }

  test("a path outside the contract is not found") {
    Control.withResource(Loopback.open(new QuietFetcher())) { loop =>
      ApiFixture.expectProblem(loop.send(Request.get(loop.url("/v1/gaugeSamples"))), NotFound)
    }
  }

  test("scheme stripping applies only to leading http or https URIs and embedded :// returns 404") {
    assert(Route.of("http://127.0.0.1/v1/hubs") == Some(Route.Hubs))
    assert(Route.of("https://127.0.0.1/v1/hubs") == Some(Route.Hubs))
    assert(Route.of("HTTP://127.0.0.1/v1/hubs") == Some(Route.Hubs))
    assert(Route.of("HtTpS://127.0.0.1/v1/hubs/hall:scrape") == Some(Route.Scrape("hall")))
    assert(Route.of("/prefix/http://example.com/v1/hubs").isEmpty)
    assert(Route.of("/v1/hubs/a://b/v1/hubs").isEmpty)
    assert(Route.of("ftp://127.0.0.1/v1/hubs").isEmpty)
    assert(Route.of("/v1/hubs/:scrape").isEmpty)
    assert(Route.of("/v1/hubs/%3Ascrape").isEmpty)
    assert(Route.of("/v1/hubs/%3ascrape").isEmpty)

    val ids = new SequenceIds
    val server = ApiFixture.platform(new MemoryReadingStore(ids), ids, new PrometheusTextParser(), new QuietFetcher())
    ApiFixture.assertProblem(server.route(Request.get("/prefix/http://example.com/v1/hubs")), NotFound)
    ApiFixture.assertProblem(server.route(Request.get("/v1/hubs/a://b/v1/hubs")), NotFound)
    ApiFixture.assertProblem(server.route(Request.post("/v1/hubs/:scrape")), NotFound)
    ApiFixture.assertProblem(server.route(Request.get("/v1/hubs/:scrape")), NotFound)
    ApiFixture.assertProblem(server.route(Request.post("/v1/hubs/%3Ascrape")), NotFound)
    assert(server.route(Request.get("HTTP://127.0.0.1/v1/hubs")).statusCode == 200)
  }

  test("PlatformServer.route returns 400 INVALID_ARGUMENT for invalid path ids and 405 before path-id checks") {
    val ids = new SequenceIds
    val server = ApiFixture.platform(new MemoryReadingStore(ids), ids, new PrometheusTextParser(), new QuietFetcher())
    val validResource = "a1b2c3d4e5f678901234"

    val badCases = Vector(
      (Request.get("http://127.0.0.1/v1/hubs/BAD!"), "hub"),
      (Request.post("http://127.0.0.1/v1/hubs/BAD!:scrape"), "hub"),
      (Request.get("http://127.0.0.1/v1/hubs/hall/sensors/BAD!"), "sensor"),
      (Request.get("http://127.0.0.1/v1/hubs/hall/sensors/living-room/samples/BAD!"), "sample"),
      (Request.get("http://127.0.0.1/v1/hubs/hall/scrapes/BAD!"), "scrape"),
      (Request.get(s"http://127.0.0.1/v1/hubs/BAD!/sensors/BAD!/samples/$validResource"), "hub"),
    )
    badCases.foreach { (request, field) =>
      val detail = s"$field must match the $field id pattern."
      val body = ApiFixture.expectProblem(
        server.route(request),
        ProblemShape(400, "INVALID_ARGUMENT", "invalid-argument", "Invalid argument", detail),
      )
      assert(ApiFixture.stringField(ApiFixture.firstFieldError(body), "parameter") == field)
    }

    val badMethodAndId = server.route(Request.post("http://127.0.0.1/v1/hubs/BAD!"))
    ApiFixture.assertProblem(
      badMethodAndId,
      ProblemShape(
        405,
        "METHOD_NOT_ALLOWED",
        "method-not-allowed",
        "Method not allowed",
        "This method is not allowed on this path.",
      ),
    )
    assert(badMethodAndId.header("Allow") == Some("GET, PATCH, DELETE"))
  }

  test("missing parent hubs and sensors return 404 across nested read routes") {
    val ids = new SequenceIds
    val server = ApiFixture.platform(new MemoryReadingStore(ids), ids, new PrometheusTextParser(), new QuietFetcher())
    val validResource = "a1b2c3d4e5f678901234"
    assert(server.route(ApiFixture.createHubRequest("http://127.0.0.1", "hall")).statusCode == 201)

    val missingPaths = Vector(
      "/v1/hubs/missing",
      "/v1/hubs/missing/sensors",
      "/v1/hubs/missing/sensors/living-room",
      "/v1/hubs/hall/sensors/missing",
      "/v1/hubs/missing/sensors/living-room/samples",
      "/v1/hubs/hall/sensors/missing/samples",
      s"/v1/hubs/missing/sensors/living-room/samples/$validResource",
      s"/v1/hubs/hall/sensors/missing/samples/$validResource",
      "/v1/hubs/missing/scrapes",
      s"/v1/hubs/missing/scrapes/$validResource",
    )
    missingPaths.foreach { path =>
      ApiFixture.assertProblem(server.route(Request.get(s"http://127.0.0.1$path")), NotFound)
    }
  }

  test("PlatformServer ignores duplicate X-Request-Id headers and generates a fresh request id") {
    val ids = new SequenceIds
    val server = ApiFixture.platform(new MemoryReadingStore(ids), ids, new PrometheusTextParser(), new QuietFetcher())
    val duplicateRequest = Request
      .get("http://127.0.0.1/v1/hubs")
      .addHeader("X-Request-Id", "req-first-0001")
      .addHeader("X-Request-Id", "req-second-0002")
    val response = server.route(duplicateRequest)
    assert(response.statusCode == 200)
    val emitted = response.header("X-Request-Id").getOrElse(fail("Missing X-Request-Id header."))
    assert(emitted != "req-first-0001")
    assert(emitted != "req-second-0002")
  }

  test("Route.resolve checks allowed methods before validating path ids and matches Route.isAllowed") {
    val validResource = "a1b2c3d4e5f678901234"
    assert(Route.Hub("BAD!").resolve(HttpMethod.POST) == RouteResolution.MethodNotAllowed("GET, PATCH, DELETE"))
    assert(Route.Hub("BAD!").resolve(HttpMethod.GET) == RouteResolution.InvalidPathId("hub"))
    assert(Route.Sample("BAD!", "BAD!", "BAD!").resolve(HttpMethod.GET) == RouteResolution.InvalidPathId("hub"))
    assert(Route.Sample("hall", "BAD!", "BAD!").resolve(HttpMethod.GET) == RouteResolution.InvalidPathId("sensor"))
    assert(Route.Sample("hall", "living-room", "BAD!").resolve(HttpMethod.GET) == RouteResolution.InvalidPathId("sample"))
    assert(
      Route.Sample("hall", "living-room", validResource).resolve(HttpMethod.GET) ==
        RouteResolution.Matched(
          Endpoint.GetSample(HubId.trusted("hall"), SensorId.trusted("living-room"), ResourceId.trusted(validResource))
        )
    )
    assert(Route.OneScrape("hall", "BAD!").target == Left("scrape"))
    assert(
      Route.OneScrape("hall", validResource).target ==
        Right(Target.OneScrape(HubId.trusted("hall"), ResourceId.trusted(validResource)))
    )

    val routes = Vector(
      Route.Hubs,
      Route.Hub("hall"),
      Route.Scrape("hall"),
      Route.Sensors("hall"),
      Route.Sensor("hall", "living-room"),
      Route.Samples("hall", "living-room"),
      Route.Sample("hall", "living-room", validResource),
      Route.Scrapes("hall"),
      Route.OneScrape("hall", validResource),
    )
    val methods = Vector(
      HttpMethod.GET,
      HttpMethod.POST,
      HttpMethod.PATCH,
      HttpMethod.PUT,
      HttpMethod.DELETE,
      HttpMethod.HEAD,
      HttpMethod.OPTIONS,
    )
    for
      route <- routes
      method <- methods
    do
      val resolved = route.resolve(method)
      if route.isAllowed(method) then
        resolved match
          case RouteResolution.Matched(_) => ()
          case other                      => fail(s"Expected Matched, got $other.")
      else assert(resolved == RouteResolution.MethodNotAllowed(route.allow))
  }

  test("create and get hub echo valid X-Request-Id, replace invalid X-Request-Id, and stamp no-store") {
    val ids = new SequenceIds
    val server = ApiFixture.platform(new MemoryReadingStore(ids), ids, new PrometheusTextParser(), new QuietFetcher())

    val createResp = server.route(
      ApiFixture.createHubRequest("http://127.0.0.1", "hall").setHeader("X-Request-Id", "req-custom-0001")
    )
    assert(createResp.statusCode == 201)
    assert(createResp.header("Location") == Some("/v1/hubs/hall"))
    assert(createResp.header("Cache-Control") == Some("no-store"))
    assert(createResp.header("X-Request-Id") == Some("req-custom-0001"))

    val getHubResp = server.route(Request.get("http://127.0.0.1/v1/hubs/hall").setHeader("X-Request-Id", "bad id!"))
    assert(getHubResp.statusCode == 200)
    assert(getHubResp.header("Cache-Control") == Some("no-store"))
    assert(getHubResp.header("X-Request-Id").exists(_ != "bad id!"))
    val hubBody = ApiFixture.json(getHubResp)
    assert(ApiFixture.stringField(hubBody, "name") == "hubs/hall")
    assert(ApiFixture.stringField(hubBody, "metrics_url") == "http://127.0.0.1/metrics")
    assert(ApiFixture.stringField(hubBody, "create_time") == "2026-12-02T15:00:00Z")
    assert(ApiFixture.stringField(hubBody, "update_time") == "2026-12-02T15:00:00Z")
  }

  test("patch hub updates under wildcard mask, treats empty mask as no-op, and rejects bad mask, bad url, or missing hub") {
    val clock = new MutableClock(ApiFixture.When)
    val ids = new SequenceIds
    val server = ApiFixture.platform(new MemoryReadingStore(ids), ids, new PrometheusTextParser(), new QuietFetcher(), clock)
    assert(server.route(ApiFixture.createHubRequest("http://127.0.0.1", "hall")).statusCode == 201)

    clock.set(ApiFixture.When.plusSeconds(30))
    val patchedStar = server.route(
      Request
        .patch("http://127.0.0.1/v1/hubs/hall?update_mask=*")
        .withJsonContent("""{"metrics_url":"http://127.0.0.2/metrics"}""")
    )
    assert(patchedStar.statusCode == 200)
    assert(patchedStar.header("Cache-Control") == Some("no-store"))
    val patchedBody = ApiFixture.json(patchedStar)
    assert(ApiFixture.stringField(patchedBody, "metrics_url") == "http://127.0.0.2/metrics")
    assert(ApiFixture.stringField(patchedBody, "create_time") == "2026-12-02T15:00:00Z")
    assert(ApiFixture.stringField(patchedBody, "update_time") == "2026-12-02T15:00:30Z")

    val emptyMaskPatch = server.route(
      Request
        .patch("http://127.0.0.1/v1/hubs/hall?update_mask=")
        .withJsonContent("""{"metrics_url":"http://127.0.0.3/metrics"}""")
    )
    assert(emptyMaskPatch.statusCode == 200)
    assert(ApiFixture.stringField(ApiFixture.json(emptyMaskPatch), "metrics_url") == "http://127.0.0.2/metrics")

    val invalidEmptyMaskPatch = server.route(
      Request
        .patch("http://127.0.0.1/v1/hubs/hall?update_mask=")
        .withJsonContent("""{"metrics_url":"https://127.0.0.3/other"}""")
    )
    val invalidEmptyMaskErr = ApiFixture.firstFieldError(
      ApiFixture.expectProblem(
        invalidEmptyMaskPatch,
        ProblemShape(
          400,
          "INVALID_ARGUMENT",
          "invalid-argument",
          "Invalid argument",
          "metrics_url must be an http URL with path /metrics and no userinfo.",
        ),
      )
    )
    assert(ApiFixture.stringField(invalidEmptyMaskErr, "pointer") == "#/metrics_url")

    val badMaskPatch = server.route(
      Request
        .patch("http://127.0.0.1/v1/hubs/hall?update_mask=other")
        .withJsonContent("""{"metrics_url":"http://127.0.0.3/metrics"}""")
    )
    val badMaskErr = ApiFixture.firstFieldError(
      ApiFixture.expectProblem(
        badMaskPatch,
        ProblemShape(
          400,
          "INVALID_ARGUMENT",
          "invalid-argument",
          "Invalid argument",
          "update_mask must be empty, *, or metrics_url.",
        ),
      )
    )
    assert(ApiFixture.stringField(badMaskErr, "parameter") == "update_mask")

    ApiFixture.assertProblem(
      server.route(Request.patch("http://127.0.0.1/v1/hubs/missing").withJsonContent("""{}""")),
      NotFound,
    )
  }

  test("scrape and read routes return scrape and sensor details with no-store and 404 for missing scrape") {
    val ids = new SequenceIds
    val fetcher = new ScriptedFetcher(Reply.text(ApiFixture.LivingRoom))
    val server = ApiFixture.platform(new MemoryReadingStore(ids), ids, new PrometheusTextParser(), fetcher)
    assert(server.route(ApiFixture.createHubRequest("http://127.0.0.1", "hall")).statusCode == 201)

    val scrapeResp = server.route(Request.post("http://127.0.0.1/v1/hubs/hall:scrape"))
    assert(scrapeResp.statusCode == 201)
    assert(scrapeResp.header("Cache-Control") == Some("no-store"))
    val scrapeLocation = scrapeResp.header("Location").getOrElse(fail("Missing scrape Location."))

    val getScrape = server.route(Request.get(s"http://127.0.0.1$scrapeLocation"))
    assert(getScrape.statusCode == 200)
    assert(getScrape.header("Cache-Control") == Some("no-store"))
    val scrapeJson = ApiFixture.json(getScrape)
    assert(ApiFixture.stringField(scrapeJson, "state") == "SUCCEEDED")
    assert(ApiFixture.longField(scrapeJson, "http_status") == 200L)
    assert(ApiFixture.longField(scrapeJson, "sensor_count") == 1L)
    assert(ApiFixture.longField(scrapeJson, "sample_count") == 6L)
    ApiFixture.assertProblem(
      server.route(Request.get("http://127.0.0.1/v1/hubs/hall/scrapes/99999999999999999999")),
      NotFound,
    )

    val getSensor = server.route(Request.get("http://127.0.0.1/v1/hubs/hall/sensors/living-room"))
    assert(getSensor.statusCode == 200)
    assert(getSensor.header("Cache-Control") == Some("no-store"))
    val sensorJson = ApiFixture.json(getSensor)
    assert(ApiFixture.stringField(sensorJson, "name") == "hubs/hall/sensors/living-room")
    assert(ApiFixture.stringField(sensorJson, "display_name") == "living-room")
    assert(ApiFixture.stringField(sensorJson, "mac") == "A4:C1:38:02:83:F4")
    assert(ApiFixture.arrayField(sensorJson, "latest_samples").length == 6)
  }

  test("sample window filtering enforces half-open bounds, reversed-window 400, and immutable Cache-Control on found samples") {
    val clock = new MutableClock(ApiFixture.When)
    val ids = new SequenceIds
    val fetcher = new ScriptedFetcher(Reply.text(ApiFixture.LivingRoom), Reply.text(ApiFixture.TemperatureLine))
    val server = ApiFixture.platform(new MemoryReadingStore(ids), ids, new PrometheusTextParser(), fetcher, clock)
    assert(server.route(ApiFixture.createHubRequest("http://127.0.0.1", "hall")).statusCode == 201)

    clock.set(ApiFixture.When.plusSeconds(60))
    assert(server.route(Request.post("http://127.0.0.1/v1/hubs/hall:scrape")).statusCode == 201)
    clock.set(ApiFixture.When.plusSeconds(120))
    assert(server.route(Request.post("http://127.0.0.1/v1/hubs/hall:scrape")).statusCode == 201)

    val filteredSamples = server.route(
      Request.get(
        "http://127.0.0.1/v1/hubs/hall/sensors/living-room/samples?metric=mijia_temperature_celsius&interval_start=2026-12-02T15:01:00Z&interval_end=2026-12-02T15:02:00Z"
      )
    )
    assert(filteredSamples.statusCode == 200)
    assert(filteredSamples.header("Cache-Control") == Some("no-store"))
    val sampleRows = ApiFixture.arrayField(ApiFixture.json(filteredSamples), "samples")
    assert(sampleRows.length == 1)
    val sampleObj = sampleRows.headOption match
      case Some(obj: JSON.JSONObject) => obj
      case other                      => fail(s"Expected sample JSON object, got $other.")
    val sampleName = ApiFixture.stringField(sampleObj, "name")
    assert(ApiFixture.stringField(sampleObj, "metric") == "mijia_temperature_celsius")
    assert(ApiFixture.stringField(sampleObj, "observed_at") == "2026-12-02T15:01:00Z")

    val reversedWindow = server.route(
      Request.get(
        "http://127.0.0.1/v1/hubs/hall/sensors/living-room/samples?interval_start=2026-12-02T15:02:00Z&interval_end=2026-12-02T15:01:00Z"
      )
    )
    val reversedErr = ApiFixture.firstFieldError(
      ApiFixture.expectProblem(
        reversedWindow,
        ProblemShape(
          400,
          "INVALID_ARGUMENT",
          "invalid-argument",
          "Invalid argument",
          "interval_end must be later than interval_start.",
        ),
      )
    )
    assert(ApiFixture.stringField(reversedErr, "parameter") == "interval_end")

    val getSample = server.route(Request.get(s"http://127.0.0.1/v1/$sampleName"))
    assert(getSample.statusCode == 200)
    assert(getSample.header("Cache-Control") == Some("private, max-age=31536000, immutable"))
    assert(ApiFixture.stringField(ApiFixture.json(getSample), "name") == sampleName)

    val missingSample =
      server.route(Request.get("http://127.0.0.1/v1/hubs/hall/sensors/living-room/samples/99999999999999999999"))
    ApiFixture.assertProblem(missingSample, NotFound)
  }

  test("delete hub enforces force precondition, rejects invalid force, cascades with force=true, and deletes empty hubs") {
    val ids = new SequenceIds
    val fetcher = new ScriptedFetcher(Reply.text(ApiFixture.TemperatureLine))
    val server = ApiFixture.platform(new MemoryReadingStore(ids), ids, new PrometheusTextParser(), fetcher)
    assert(server.route(ApiFixture.createHubRequest("http://127.0.0.1", "hall")).statusCode == 201)
    assert(server.route(Request.post("http://127.0.0.1/v1/hubs/hall:scrape")).statusCode == 201)

    val blockedDelete = server.route(Request.delete("http://127.0.0.1/v1/hubs/hall?force=false"))
    ApiFixture.assertProblem(
      blockedDelete,
      ProblemShape(
        400,
        "FAILED_PRECONDITION",
        "failed-precondition",
        "Failed precondition",
        "The hub still has sensors, samples, or scrapes. Retry with force=true to delete them, or leave the hub.",
      ),
    )

    val badForce = server.route(Request.delete("http://127.0.0.1/v1/hubs/hall?force=maybe"))
    val badForceErr = ApiFixture.firstFieldError(
      ApiFixture.expectProblem(
        badForce,
        ProblemShape(400, "INVALID_ARGUMENT", "invalid-argument", "Invalid argument", "force must be true or false."),
      )
    )
    assert(ApiFixture.stringField(badForceErr, "parameter") == "force")

    val cascadeDelete = server.route(Request.delete("http://127.0.0.1/v1/hubs/hall?force=true"))
    assert(cascadeDelete.statusCode == 204)
    assert(cascadeDelete.header("Cache-Control") == Some("no-store"))
    ApiFixture.assertProblem(server.route(Request.delete("http://127.0.0.1/v1/hubs/hall")), NotFound)

    assert(server.route(ApiFixture.createHubRequest("http://127.0.0.1", "empty")).statusCode == 201)
    assert(server.route(Request.delete("http://127.0.0.1/v1/hubs/empty")).statusCode == 204)
  }

  test("Route.normalizePath enforces RFC 3986 authority delimiters and underHub guards scrape suffix") {
    assert(Route.normalizePath("http://127.0.0.1?x=/v1/hubs") == "/")
    assert(Route.normalizePath("http://127.0.0.1#/v1/hubs") == "/")
    assert(Route.normalizePath("https://127.0.0.1") == "/")
    assert(Route.normalizePath("http://127.0.0.1/v1/hubs?hub_id=hall") == "/v1/hubs")
    assert(Route.normalizePath("http://127.0.0.1/v1/hubs#section") == "/v1/hubs")
    assert(Route.normalizePath("http://127.0.0.1/v1/hubs/hall%3Ascrape?a=1#b") == "/v1/hubs/hall:scrape")
    assert(Route.normalizePath("/v1/hubs/hall%3ascrape") == "/v1/hubs/hall:scrape")

    assert(Route.of("http://127.0.0.1?x=/v1/hubs").isEmpty)
    assert(Route.of("http://127.0.0.1#/v1/hubs").isEmpty)
    assert(Route.of("http://127.0.0.1").isEmpty)
    assert(Route.of("http://127.0.0.1/v1/hubs?hub_id=hall") == Some(Route.Hubs))
    assert(Route.of("http://127.0.0.1/v1/hubs#frag") == Some(Route.Hubs))
    assert(Route.of("http://127.0.0.1/v1/hubs/a") == Some(Route.Hub("a")))
    assert(Route.of("/v1/hubs/hall/sensors/foo:scrape") == Some(Route.Sensor("hall", "foo:scrape")))

    val ids = new SequenceIds
    val server = ApiFixture.platform(new MemoryReadingStore(ids), ids, new PrometheusTextParser(), new QuietFetcher())
    ApiFixture.assertProblem(server.route(Request.get("http://127.0.0.1?x=/v1/hubs")), NotFound)
    ApiFixture.assertProblem(server.route(Request.get("http://127.0.0.1#/v1/hubs")), NotFound)

    assert(Route.Hubs.allow == "GET, POST")
    assert(Route.Hub("hall").allow == "GET, PATCH, DELETE")
    assert(Route.Scrape("hall").allow == "POST")
    assert(Route.Sensors("hall").allow == "GET")
  }

  test("all nine Route variants advertise exact Allow headers and read-only sub-routes reject writes with 405") {
    val validResource = "a1b2c3d4e5f678901234"
    val expectedAllows = Vector(
      (Route.Hubs, "GET, POST"),
      (Route.Hub("hall"), "GET, PATCH, DELETE"),
      (Route.Scrape("hall"), "POST"),
      (Route.Sensors("hall"), "GET"),
      (Route.Sensor("hall", "living-room"), "GET"),
      (Route.Samples("hall", "living-room"), "GET"),
      (Route.Sample("hall", "living-room", validResource), "GET"),
      (Route.Scrapes("hall"), "GET"),
      (Route.OneScrape("hall", validResource), "GET"),
    )
    assert(expectedAllows.length == 9)
    expectedAllows.foreach { (route, allow) =>
      assert(route.allow == allow)
    }

    val ids = new SequenceIds
    val server = ApiFixture.platform(new MemoryReadingStore(ids), ids, new PrometheusTextParser(), new QuietFetcher())
    val methodNotAllowed = ProblemShape(
      405,
      "METHOD_NOT_ALLOWED",
      "method-not-allowed",
      "Method not allowed",
      "This method is not allowed on this path.",
    )
    val readOnlyPaths = Vector(
      "/v1/hubs/hall/sensors",
      "/v1/hubs/hall/sensors/living-room",
      "/v1/hubs/hall/sensors/living-room/samples",
      s"/v1/hubs/hall/sensors/living-room/samples/$validResource",
      "/v1/hubs/hall/scrapes",
      s"/v1/hubs/hall/scrapes/$validResource",
    )
    readOnlyPaths.foreach { path =>
      Vector(Request.post(s"http://127.0.0.1$path"), Request.delete(s"http://127.0.0.1$path")).foreach { req =>
        val resp = server.route(req)
        ApiFixture.assertProblem(resp, methodNotAllowed)
        assert(resp.header("Allow") == Some("GET"))
      }
    }
  }

  test("X-Request-Id enforces 1..128 boundary lengths and rejects CRLF and control characters") {
    val ids = new SequenceIds
    val server = ApiFixture.platform(new MemoryReadingStore(ids), ids, new PrometheusTextParser(), new QuietFetcher())

    val accepted = Vector("a", "a" * 128)
    accepted.foreach { validId =>
      assert(IdPattern.isRequestId(validId))
      val resp = server.route(Request.get("http://127.0.0.1/v1/hubs").setHeader("X-Request-Id", validId))
      assert(resp.statusCode == 200)
      assert(resp.header("X-Request-Id") == Some(validId))
    }

    val rejected = Vector(
      "",
      "a" * 129,
      "req\r\ninjected: true",
      "req\ninjected",
      "req\u0000nul",
      "req\ttab",
    )
    rejected.foreach { invalidId =>
      assert(!IdPattern.isRequestId(invalidId))
      val rawRequest = Request
        .get("http://127.0.0.1/v1/hubs")
        .withHeaders(HttpMultiMap.empty.set("X-Request-Id", invalidId))
      val resp = server.route(rawRequest)
      assert(resp.statusCode == 200)
      val emitted = resp.header("X-Request-Id").getOrElse(fail("Missing regenerated X-Request-Id."))
      assert(emitted != invalidId)
      assert(IdPattern.isRequestId(emitted))
    }
  }
