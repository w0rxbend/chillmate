package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.ApiFixture
import com.worxbend.chillmate.platform.Loopback
import com.worxbend.chillmate.platform.ProblemShape
import com.worxbend.chillmate.platform.QuietFetcher
import com.worxbend.chillmate.platform.Reply
import com.worxbend.chillmate.platform.ScriptedFetcher
import com.worxbend.chillmate.platform.domain.HubId
import com.worxbend.chillmate.platform.domain.ResourceId
import com.worxbend.chillmate.platform.domain.SensorId
import com.worxbend.chillmate.platform.domain.SequenceIds
import com.worxbend.chillmate.platform.parse.PrometheusTextParser
import com.worxbend.chillmate.platform.store.MemoryReadingStore

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicReference
import wvlet.uni.control.Control
import wvlet.uni.http.HttpMethod
import wvlet.uni.http.Request
import wvlet.uni.json.JSON
import wvlet.uni.test.UniTest

class RouteTest extends UniTest:
  private val NotFound =
    ProblemShape(404, "NOT_FOUND", "not-found", "Not found", "The resource does not exist.")

  test("methodNotAllowed") {
    Control.withResource(Loopback.open(new QuietFetcher())) { loop =>
      val response = loop.send(Request.post(loop.url("/v1/hubs/hall")))
      ApiFixture.expectProblem(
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
    assert(Route.of("/prefix/http://example.com/v1/hubs").isEmpty)
    assert(Route.of("/v1/hubs/a://b/v1/hubs").isEmpty)
    assert(Route.of("ftp://127.0.0.1/v1/hubs").isEmpty)

    val ids = new SequenceIds
    val server = ApiFixture.platform(new MemoryReadingStore(ids), ids, new PrometheusTextParser(), new QuietFetcher())
    ApiFixture.expectProblem(server.route(Request.get("/prefix/http://example.com/v1/hubs")), NotFound)
    ApiFixture.expectProblem(server.route(Request.get("/v1/hubs/a://b/v1/hubs")), NotFound)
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
      if route.isAllowed(method) then assert(resolved.isInstanceOf[RouteResolution.Matched])
      else assert(resolved == RouteResolution.MethodNotAllowed(route.allow))
  }

  test("hub CRUD, read routes, sample window filtering, and Cache-Control immutable contract") {
    val now = new AtomicReference[Instant](ApiFixture.When)
    val mutableClock = new Clock:
      override def getZone: ZoneId = ZoneOffset.UTC
      override def withZone(zone: ZoneId): Clock = this
      override def instant(): Instant = now.get()

    val ids = new SequenceIds
    val store = new MemoryReadingStore(ids)
    val fetcher = new ScriptedFetcher(Reply.text(ApiFixture.LivingRoom), Reply.text(ApiFixture.TemperatureLine))
    val scrapes = new com.worxbend.chillmate.platform.scrape.ScrapeService(
      ApiFixture.openGate(fetcher.fetch),
      com.worxbend.chillmate.platform.scrape.LatestExposition.open,
      new PrometheusTextParser(),
      store,
      mutableClock,
      ids,
    )
    val server = new PlatformServer(
      com.worxbend.chillmate.platform.config.ServerConfig(0),
      mutableClock,
      ids,
      store,
      scrapes,
    )

    // Create hub with valid X-Request-Id echo.
    val createResp = server.route(
      ApiFixture.createHubRequest("http://127.0.0.1", "hall").setHeader("X-Request-Id", "req-custom-0001")
    )
    assert(createResp.statusCode == 201)
    assert(createResp.header("Location") == Some("/v1/hubs/hall"))
    assert(createResp.header("Cache-Control") == Some("no-store"))
    assert(createResp.header("X-Request-Id") == Some("req-custom-0001"))

    // GET hub returns exact fields and replaces invalid X-Request-Id.
    val getHubResp = server.route(Request.get("http://127.0.0.1/v1/hubs/hall").setHeader("X-Request-Id", "bad id!"))
    assert(getHubResp.statusCode == 200)
    assert(getHubResp.header("Cache-Control") == Some("no-store"))
    assert(getHubResp.header("X-Request-Id").exists(_ != "bad id!"))
    val hubBody = ApiFixture.json(getHubResp)
    assert(ApiFixture.stringField(hubBody, "name") == "hubs/hall")
    assert(ApiFixture.stringField(hubBody, "metrics_url") == "http://127.0.0.1/metrics")
    assert(ApiFixture.stringField(hubBody, "create_time") == "2026-12-02T15:00:00Z")
    assert(ApiFixture.stringField(hubBody, "update_time") == "2026-12-02T15:00:00Z")

    // PATCH with update_mask=* advances update_time; empty mask is a no-op; bad mask is 400; missing hub is 404.
    now.set(ApiFixture.When.plusSeconds(30))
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

    ApiFixture.expectProblem(
      server.route(Request.patch("http://127.0.0.1/v1/hubs/missing").withJsonContent("""{}""")),
      NotFound,
    )

    // Scrape twice at distinct timestamps so window filtering can distinguish inclusive start / exclusive end.
    now.set(ApiFixture.When.plusSeconds(60))
    val firstScrape = server.route(Request.post("http://127.0.0.1/v1/hubs/hall:scrape"))
    assert(firstScrape.statusCode == 201)
    assert(firstScrape.header("Cache-Control") == Some("no-store"))
    val firstScrapeLocation = firstScrape.header("Location").getOrElse(fail("Missing scrape Location."))

    now.set(ApiFixture.When.plusSeconds(120))
    val secondScrape = server.route(Request.post("http://127.0.0.1/v1/hubs/hall:scrape"))
    assert(secondScrape.statusCode == 201)

    // GET single scrape returns 200 with Cache-Control: no-store; missing scrape returns 404.
    val getScrape = server.route(Request.get(s"http://127.0.0.1$firstScrapeLocation"))
    assert(getScrape.statusCode == 200)
    assert(getScrape.header("Cache-Control") == Some("no-store"))
    val scrapeJson = ApiFixture.json(getScrape)
    assert(ApiFixture.stringField(scrapeJson, "state") == "SUCCEEDED")
    assert(ApiFixture.longField(scrapeJson, "http_status") == 200L)
    assert(ApiFixture.longField(scrapeJson, "sensor_count") == 1L)
    assert(ApiFixture.longField(scrapeJson, "sample_count") == 6L)
    ApiFixture.expectProblem(
      server.route(Request.get("http://127.0.0.1/v1/hubs/hall/scrapes/99999999999999999999")),
      NotFound,
    )

    // GET single sensor returns display_name, mac, latest_samples with Cache-Control: no-store.
    val getSensor = server.route(Request.get("http://127.0.0.1/v1/hubs/hall/sensors/living-room"))
    assert(getSensor.statusCode == 200)
    assert(getSensor.header("Cache-Control") == Some("no-store"))
    val sensorJson = ApiFixture.json(getSensor)
    assert(ApiFixture.stringField(sensorJson, "name") == "hubs/hall/sensors/living-room")
    assert(ApiFixture.stringField(sensorJson, "display_name") == "living-room")
    assert(ApiFixture.stringField(sensorJson, "mac") == "A4:C1:38:02:83:F4")
    assert(ApiFixture.arrayField(sensorJson, "latest_samples").length == 6)

    // GET samples filtered by metric and [interval_start, interval_end) window.
    val filteredSamples = server.route(
      Request.get(
        "http://127.0.0.1/v1/hubs/hall/sensors/living-room/samples?metric=mijia_temperature_celsius&interval_start=2026-12-02T15:01:00Z&interval_end=2026-12-02T15:02:00Z"
      )
    )
    assert(filteredSamples.statusCode == 200)
    assert(filteredSamples.header("Cache-Control") == Some("no-store"))
    val sampleRows = ApiFixture.arrayField(ApiFixture.json(filteredSamples), "samples")
    assert(sampleRows.length == 1)
    val sampleObj = sampleRows.head.asInstanceOf[JSON.JSONObject]
    val sampleName = ApiFixture.stringField(sampleObj, "name")
    assert(ApiFixture.stringField(sampleObj, "metric") == "mijia_temperature_celsius")
    assert(ApiFixture.stringField(sampleObj, "observed_at") == "2026-12-02T15:01:00Z")

    // Reversed interval_end < interval_start returns 400.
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

    // GET single sample returns 200 with Cache-Control: private, max-age=31536000, immutable.
    val getSample = server.route(Request.get(s"http://127.0.0.1/v1/$sampleName"))
    assert(getSample.statusCode == 200)
    assert(getSample.header("Cache-Control") == Some("private, max-age=31536000, immutable"))
    assert(ApiFixture.stringField(ApiFixture.json(getSample), "name") == sampleName)

    // Missing sample returns 404 with Cache-Control: no-store (never immutable).
    val missingSample =
      server.route(Request.get("http://127.0.0.1/v1/hubs/hall/sensors/living-room/samples/99999999999999999999"))
    ApiFixture.expectProblem(missingSample, NotFound)

    // DELETE hub: force=false blocked, force=maybe invalid, force=true cascades with 204, repeated delete is 404.
    val blockedDelete = server.route(Request.delete("http://127.0.0.1/v1/hubs/hall?force=false"))
    ApiFixture.expectProblem(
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
    ApiFixture.expectProblem(server.route(Request.delete("http://127.0.0.1/v1/hubs/hall")), NotFound)

    // Empty hub deletes cleanly without force=true.
    assert(server.route(ApiFixture.createHubRequest("http://127.0.0.1", "empty")).statusCode == 201)
    assert(server.route(Request.delete("http://127.0.0.1/v1/hubs/empty")).statusCode == 204)
  }
