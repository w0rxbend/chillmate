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
import com.worxbend.chillmate.platform.domain.PageCursor
import com.worxbend.chillmate.platform.domain.ResourceId
import com.worxbend.chillmate.platform.domain.SampleKey
import com.worxbend.chillmate.platform.domain.SampleQuery
import com.worxbend.chillmate.platform.domain.SampleRecord
import com.worxbend.chillmate.platform.domain.SampleWindow
import com.worxbend.chillmate.platform.domain.ScrapeKey
import com.worxbend.chillmate.platform.domain.ScrapeOutcome
import com.worxbend.chillmate.platform.domain.ScrapeRecord
import com.worxbend.chillmate.platform.domain.SensorId
import com.worxbend.chillmate.platform.domain.SequenceIds
import com.worxbend.chillmate.platform.parse.PrometheusTextParser
import com.worxbend.chillmate.platform.store.CursorStore
import com.worxbend.chillmate.platform.store.MemoryReadingStore

import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import wvlet.uni.control.Control
import wvlet.uni.http.Request
import wvlet.uni.json.JSON
import wvlet.uni.test.UniTest

class PageTokenTest extends UniTest:
  test("sameTimestampIsNotSkipped") {
    val line = ApiFixture.TemperatureLine
    val fetcher = new ScriptedFetcher(Reply.text(line), Reply.text(line))
    Control.withResource(Loopback.open(fetcher)) { loop =>
      assert(ApiFixture.createHub(loop, "hall").statusCode == 201)
      assert(loop.send(Request.post(loop.url("/v1/hubs/hall:scrape"))).statusCode == 201)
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
    Control.withResource(Loopback.open(new QuietFetcher())) { loop =>
        (0 to 50).foreach { index =>
          val id = f"h$index%03d"
          assert(ApiFixture.createHub(loop, id).statusCode == 201)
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
          ProblemShape(
            400,
            "INVALID_ARGUMENT",
            "invalid-argument",
            "Invalid argument",
            "page_size must be an integer greater than or equal to 0.",
          ),
        )
        val error = ApiFixture.firstFieldError(body)
        assert(ApiFixture.stringField(error, "parameter") == "page_size")
        assert(ApiFixture.stringField(error, "code") == "INVALID_ARGUMENT")
    }
  }

  test("sample fingerprints distinguish omitted metric from empty metric and resist separator injection") {
    val hub = HubId.trusted("hall")
    val sensor = SensorId.trusted("living-room")
    val omitted = Paging.samples(SampleQuery(hub, sensor, SampleWindow(None, None, None), None, 10))
    val empty = Paging.samples(SampleQuery(hub, sensor, SampleWindow(Some(""), None, None), None, 10))
    assert(omitted.fingerprint != empty.fingerprint)

    val timestamp = Instant.parse("2026-12-02T15:00:00Z")
    val injected = Paging.samples(
      SampleQuery(hub, sensor, SampleWindow(Some("a\u001f2026-12-02T15:00:00Z"), None, None), None, 10)
    )
    val separate = Paging.samples(
      SampleQuery(hub, sensor, SampleWindow(Some("a"), Some(timestamp), None), None, 10)
    )
    assert(injected.fingerprint != separate.fingerprint)
  }

  test("pageRequest restricts page_size to ASCII digits and caps overflowing values at MaxPageSize") {
    assert(Paging.pageRequest(Map("page_size" -> "0"), "req-1") == Right(PageRequest(Paging.DefaultPageSize, None)))
    assert(
      Paging.pageRequest(Map("page_size" -> "99999999999999999999"), "req-1") ==
        Right(PageRequest(Paging.MaxPageSize, None))
    )
    val nonAscii = Paging.pageRequest(Map("page_size" -> "\u0661\u0660"), "req-1")
    assert(nonAscii.isLeft)
    assert(nonAscii.left.toOption.map(_.statusCode) == Some(400))
  }

  test("sampleKey and scrapeKey validate cursor resource IDs") {
    val validId = "a1b2c3d4e5f678901234"
    val validTime = "2026-12-02T15:00:00Z"
    val instant = Instant.parse(validTime)

    assert(
      Paging.sampleKey(Some(s"$validTime\u001fmijia_temperature_celsius\u001f$validId"), "req-1") ==
        Right(Some(SampleKey(instant, "mijia_temperature_celsius", ResourceId.trusted(validId))))
    )
    assert(
      Paging.scrapeKey(Some(s"$validTime\u001f$validId"), "req-1") ==
        Right(Some(ScrapeKey(instant, ResourceId.trusted(validId))))
    )

    val badSample = Paging.sampleKey(Some(s"$validTime\u001fmijia_temperature_celsius\u001fnot-valid"), "req-1")
    assert(badSample.left.toOption.map(_.statusCode) == Some(400))

    val badScrape = Paging.scrapeKey(Some(s"$validTime\u001fUPPERCASE12345678901"), "req-1")
    assert(badScrape.left.toOption.map(_.statusCode) == Some(400))

    assert(Paging.sampleKey(None, "req-1") == Right(None))
    assert(Paging.scrapeKey(None, "req-1") == Right(None))
    assert(Paging.sampleKey(Some(s"$validTime\u001fonly-two"), "req-1").left.toOption.map(_.statusCode) == Some(400))
    assert(Paging.scrapeKey(Some(s"not-a-time\u001f$validId"), "req-1").left.toOption.map(_.statusCode) == Some(400))
  }

  test("hubKey and sensorKey validate stored cursor keys and reject corrupted cursors") {
    assert(Paging.hubKey(None, "req-1") == Right(None))
    assert(Paging.hubKey(Some("hall"), "req-1") == Right(Some(HubId.trusted("hall"))))
    assert(Paging.hubKey(Some("INVALID_HUB!"), "req-1").left.toOption.map(_.statusCode) == Some(400))

    assert(Paging.sensorKey(None, "req-1") == Right(None))
    assert(Paging.sensorKey(Some("living-room"), "req-1") == Right(Some(SensorId.trusted("living-room"))))
    assert(
      Paging.sensorKey(Some("s0123456789abcdef0123"), "req-1") ==
        Right(Some(SensorId.trusted("s0123456789abcdef0123")))
    )
    assert(Paging.sensorKey(Some("BAD_SENSOR!"), "req-1").left.toOption.map(_.statusCode) == Some(400))

    val ids = new SequenceIds
    val store = new MemoryReadingStore(ids)
    val server = ApiFixture.platform(store, ids, new PrometheusTextParser(), new QuietFetcher())
    assert(server.route(ApiFixture.createHubRequest("http://127.0.0.1", "hall")).statusCode == 201)

    val badHubToken = ids.pageToken()
    store.putCursor(badHubToken, PageCursor("hubs", Paging.hubs.fingerprint, "BAD_HUB!"), ApiFixture.When)
    val badTokenShape = ProblemShape(
      400,
      "INVALID_ARGUMENT",
      "invalid-argument",
      "Invalid argument",
      "page_token must be an opaque token.",
    )
    val badHubResp = server.route(Request.get(s"http://127.0.0.1/v1/hubs?page_token=$badHubToken"))
    val badHubErr = ApiFixture.firstFieldError(ApiFixture.expectProblem(badHubResp, badTokenShape))
    assert(ApiFixture.stringField(badHubErr, "parameter") == "page_token")

    val hallListing = Paging.sensors(HubId.trusted("hall"))
    val badSensorToken = ids.pageToken()
    store.putCursor(badSensorToken, PageCursor("sensors", hallListing.fingerprint, "BAD_SENSOR!"), ApiFixture.When)
    val badSensorResp = server.route(Request.get(s"http://127.0.0.1/v1/hubs/hall/sensors?page_token=$badSensorToken"))
    val badSensorErr = ApiFixture.firstFieldError(ApiFixture.expectProblem(badSensorResp, badTokenShape))
    assert(ApiFixture.stringField(badSensorErr, "parameter") == "page_token")
  }

  test("bad syntax, unknown, and cross-list page_token requests return 400 problem bodies") {
    val ids = new SequenceIds
    val store = new MemoryReadingStore(ids)
    val twoSensors =
      """mijia_temperature_celsius{name="attic",mac="A4:C1:38:00:00:01"} 19.5
        |mijia_temperature_celsius{name="living-room",mac="A4:C1:38:00:00:02"} 22.0
        |mijia_humidity_percent{name="living-room",mac="A4:C1:38:00:00:02"} 48.0
        |""".stripMargin
    val fetcher = new ScriptedFetcher(Reply.text(twoSensors), Reply.text(twoSensors))
    val server = ApiFixture.platform(store, ids, new PrometheusTextParser(), fetcher)

    assert(server.route(ApiFixture.createHubRequest("http://127.0.0.1", "attic")).statusCode == 201)
    assert(server.route(ApiFixture.createHubRequest("http://127.0.0.1", "hall")).statusCode == 201)
    assert(server.route(Request.post("http://127.0.0.1/v1/hubs/hall:scrape")).statusCode == 201)
    assert(server.route(Request.post("http://127.0.0.1/v1/hubs/hall:scrape")).statusCode == 201)

    val badTokenShape = ProblemShape(
      400,
      "INVALID_ARGUMENT",
      "invalid-argument",
      "Invalid argument",
      "page_token must be an opaque token.",
    )
    val mismatchShape = ProblemShape(
      400,
      "INVALID_ARGUMENT",
      "invalid-argument",
      "Invalid argument",
      "page_token does not match this list.",
    )

    // Bad syntax, oversized (>2048 chars), and unknown valid-syntax tokens all return badPageToken.
    val unknownValidToken = new SequenceIds().pageToken()
    val oversizedToken = "a" * (IdPattern.MaxPageTokenLength + 1)
    Vector("not!a!token", "short", oversizedToken, unknownValidToken).foreach { token =>
      val resp = server.route(Request.get(s"http://127.0.0.1/v1/hubs?page_token=$token"))
      val err = ApiFixture.firstFieldError(ApiFixture.expectProblem(resp, badTokenShape))
      assert(ApiFixture.stringField(err, "parameter") == "page_token")
    }

    // Issue a hubs cursor and reject it on sensors and scrapes.
    val hubsPage = ApiFixture.json(server.route(Request.get("http://127.0.0.1/v1/hubs?page_size=1")))
    val hubsToken = ApiFixture.stringField(hubsPage, "next_page_token")
    Vector(
      s"/v1/hubs/hall/sensors?page_token=$hubsToken",
      s"/v1/hubs/hall/scrapes?page_token=$hubsToken",
      s"/v1/hubs/hall/sensors/living-room/samples?page_token=$hubsToken",
    ).foreach { path =>
      val resp = server.route(Request.get(s"http://127.0.0.1$path"))
      val err = ApiFixture.firstFieldError(ApiFixture.expectProblem(resp, mismatchShape))
      assert(ApiFixture.stringField(err, "parameter") == "page_token")
    }

    // Issue a hall sensors cursor and reject it on attic sensors.
    val sensorsPage = ApiFixture.json(server.route(Request.get("http://127.0.0.1/v1/hubs/hall/sensors?page_size=1")))
    val sensorsToken = ApiFixture.stringField(sensorsPage, "next_page_token")
    val wrongHubSensors = server.route(Request.get(s"http://127.0.0.1/v1/hubs/attic/sensors?page_token=$sensorsToken"))
    ApiFixture.assertProblem(wrongHubSensors, mismatchShape)

    // Issue a samples cursor without metric filter, reject it when metric= (empty) or a specific metric is supplied.
    val unfilteredPage =
      ApiFixture.json(server.route(Request.get("http://127.0.0.1/v1/hubs/hall/sensors/living-room/samples?page_size=1")))
    val unfilteredToken = ApiFixture.stringField(unfilteredPage, "next_page_token")
    val emptyMetricMismatch = server.route(
      Request.get(s"http://127.0.0.1/v1/hubs/hall/sensors/living-room/samples?metric=&page_token=$unfilteredToken")
    )
    ApiFixture.assertProblem(emptyMetricMismatch, mismatchShape)
    val namedMetricMismatch = server.route(
      Request.get(
        s"http://127.0.0.1/v1/hubs/hall/sensors/living-room/samples?metric=mijia_temperature_celsius&page_token=$unfilteredToken"
      )
    )
    ApiFixture.assertProblem(namedMetricMismatch, mismatchShape)

    // Overflowing page_size caps cleanly over HTTP; non-ASCII digits return 400.
    val overflow = server.route(Request.get("http://127.0.0.1/v1/hubs?page_size=99999999999999999999"))
    assert(overflow.statusCode == 200)
    assert(ApiFixture.arrayField(ApiFixture.json(overflow), "hubs").length == 2)

    val nonAscii = server.route(Request.get("http://127.0.0.1/v1/hubs?page_size=%D9%A1%D9%A0"))
    val nonAsciiErr = ApiFixture.firstFieldError(
      ApiFixture.expectProblem(
        nonAscii,
        ProblemShape(
          400,
          "INVALID_ARGUMENT",
          "invalid-argument",
          "Invalid argument",
          "page_size must be an integer greater than or equal to 0.",
        ),
      )
    )
    assert(ApiFixture.stringField(nonAsciiErr, "parameter") == "page_size")
  }

  test("PageRequest, issuePageResponse, resolveKey, and sortKey helpers enforce invariants and round-trip") {
    assert(PageRequest(1, None).size == 1)
    assert(PageRequest(Paging.MaxPageSize, Some("tok")).size == Paging.MaxPageSize)
    val _ = intercept[IllegalArgumentException](PageRequest(0, None))
    val _ = intercept[IllegalArgumentException](PageRequest(-1, None))
    val _ = intercept[IllegalArgumentException](PageRequest(Paging.MaxPageSize + 1, None))

    val ids = new SequenceIds
    val store = new MemoryReadingStore(ids)
    val paging = new Paging(store, ids, ApiFixture.clock)
    val sampleRows = Vector(ApiFixture.hub("attic"), ApiFixture.hub("hall"))
    val _ = intercept[IllegalArgumentException](
      paging.issuePageResponse(sampleRows, 0, Paging.hubs)(_.id.value, WireJson.hub)
    )
    val _ = intercept[IllegalArgumentException](
      paging.issuePageResponse(sampleRows, -3, Paging.hubs)(_.id.value, WireJson.hub)
    )

    assert(paging.resolveKey(None, Paging.hubs, "req-1")(Paging.hubKey) == Right(None))
    val goodToken = ids.pageToken()
    store.putCursor(goodToken, PageCursor("hubs", Paging.hubs.fingerprint, "hall"), ApiFixture.When)
    assert(paging.resolveKey(Some(goodToken), Paging.hubs, "req-1")(Paging.hubKey) == Right(Some(HubId.trusted("hall"))))

    val badKeyToken = ids.pageToken()
    store.putCursor(badKeyToken, PageCursor("hubs", Paging.hubs.fingerprint, "BAD_HUB!"), ApiFixture.When)
    assert(
      paging.resolveKey(Some(badKeyToken), Paging.hubs, "req-1")(Paging.hubKey).left.toOption.map(_.statusCode) ==
        Some(400)
    )
    val wrongListing = Paging.sensors(HubId.trusted("hall"))
    assert(
      paging.resolveKey(Some(goodToken), wrongListing, "req-1")(Paging.sensorKey).left.toOption.map(_.statusCode) ==
        Some(400)
    )

    val hub = HubId.trusted("hall")
    val sensor = SensorId.trusted("living-room")
    val sampleId = ResourceId.trusted("a1b2c3d4e5f678901234")
    val scrapeId = ResourceId.trusted("b2c3d4e5f67890123456")
    val observed = Instant.parse("2026-12-02T15:00:00Z")
    val sample = SampleRecord(hub, sensor, sampleId, "mijia_temperature_celsius", 22.5, observed, scrapeId)
    val encodedSample = Paging.sampleSortKey(sample)
    assert(encodedSample == "2026-12-02T15:00:00Z\u001fmijia_temperature_celsius\u001fa1b2c3d4e5f678901234")
    assert(
      Paging.sampleKey(Some(encodedSample), "req-1") ==
        Right(Some(SampleKey(observed, "mijia_temperature_celsius", sampleId)))
    )

    val scrape = ScrapeRecord(hub, scrapeId, observed, observed, ApiFixture.MetricsUrl, ScrapeOutcome.Succeeded(1, 1))
    val encodedScrape = Paging.scrapeSortKey(scrape)
    assert(encodedScrape == "2026-12-02T15:00:00Z\u001fb2c3d4e5f67890123456")
    assert(Paging.scrapeKey(Some(encodedScrape), "req-1") == Right(Some(ScrapeKey(observed, scrapeId))))
  }

  test("Paging accepts 2048-char tokens and rejects 2049-char tokens before querying CursorStore") {
    val lookupCalls = new AtomicInteger(0)
    val stored = scala.collection.mutable.HashMap.empty[String, PageCursor]
    val spyStore = new CursorStore:
      def putCursor(token: String, cursor: PageCursor, createdAt: Instant): Unit =
        stored.update(token, cursor)
      def findCursor(token: String): Option[PageCursor] =
        val _ = lookupCalls.incrementAndGet()
        stored.get(token)

    val paging = new Paging(spyStore, new SequenceIds, ApiFixture.clock)
    val token2048 = "a" * IdPattern.MaxPageTokenLength
    val token2049 = "a" * (IdPattern.MaxPageTokenLength + 1)
    assert(token2048.length == 2048)
    assert(token2049.length == 2049)

    spyStore.putCursor(token2048, PageCursor("hubs", Paging.hubs.fingerprint, "hall"), ApiFixture.When)
    assert(paging.resolveCursor(Some(token2048), Paging.hubs, "req-2048") == Right(Some("hall")))
    assert(lookupCalls.get() == 1)

    val rejected = paging.resolveCursor(Some(token2049), Paging.hubs, "req-2049")
    val rejectedResp = rejected.left.toOption.getOrElse(fail("Expected 400 for 2049-char page_token."))
    val rejectedBody = ApiFixture.expectProblem(
      rejectedResp,
      ProblemShape(400, "INVALID_ARGUMENT", "invalid-argument", "Invalid argument", "page_token must be an opaque token."),
      requireNoStore = false,
    )
    assert(ApiFixture.stringField(ApiFixture.firstFieldError(rejectedBody), "parameter") == "page_token")
    assert(lookupCalls.get() == 1)
  }

  test("GET /v1/hubs paginates across multiple pages in ascending hub_id order and omits next_page_token on final page") {
    val ids = new SequenceIds
    val server = ApiFixture.platform(new MemoryReadingStore(ids), ids, new PrometheusTextParser(), new QuietFetcher())
    Vector("hall", "attic", "cellar").foreach { id =>
      assert(server.route(ApiFixture.createHubRequest("http://127.0.0.1", id)).statusCode == 201)
    }

    val page1Resp = server.route(Request.get("http://127.0.0.1/v1/hubs?page_size=2"))
    assert(page1Resp.statusCode == 200)
    val page1 = ApiFixture.json(page1Resp)
    val page1Names = ApiFixture.arrayField(page1, "hubs").map(rowName)
    assert(page1Names == Seq("hubs/attic", "hubs/cellar"))
    val token = ApiFixture.stringField(page1, "next_page_token")
    assert(token.nonEmpty)

    val page2Resp = server.route(Request.get(s"http://127.0.0.1/v1/hubs?page_size=2&page_token=$token"))
    assert(page2Resp.statusCode == 200)
    val page2 = ApiFixture.json(page2Resp)
    assert(ApiFixture.arrayField(page2, "hubs").map(rowName) == Seq("hubs/hall"))
    assert(page2.get("next_page_token").isEmpty)
  }

  test("GET /v1/hubs/{hub}/sensors paginates across pages and hydrates latest_samples on page 2") {
    val ids = new SequenceIds
    val threeSensors =
      """mijia_temperature_celsius{name="attic",mac="A4:C1:38:00:00:01"} 18.5
        |mijia_temperature_celsius{name="cellar",mac="A4:C1:38:00:00:02"} 14.0
        |mijia_temperature_celsius{name="living-room",mac="A4:C1:38:00:00:03"} 22.5
        |mijia_humidity_percent{name="living-room",mac="A4:C1:38:00:00:03"} 49.0
        |""".stripMargin
    val fetcher = new ScriptedFetcher(Reply.text(threeSensors))
    val server = ApiFixture.platform(new MemoryReadingStore(ids), ids, new PrometheusTextParser(), fetcher)
    assert(server.route(ApiFixture.createHubRequest("http://127.0.0.1", "hall")).statusCode == 201)
    assert(server.route(Request.post("http://127.0.0.1/v1/hubs/hall:scrape")).statusCode == 201)

    val page1Resp = server.route(Request.get("http://127.0.0.1/v1/hubs/hall/sensors?page_size=2"))
    assert(page1Resp.statusCode == 200)
    val page1 = ApiFixture.json(page1Resp)
    val page1Rows = ApiFixture.arrayField(page1, "sensors").map(asJsonObject)
    assert(page1Rows.map(row => ApiFixture.stringField(row, "name")) == Seq("hubs/hall/sensors/attic", "hubs/hall/sensors/cellar"))
    assert(page1Rows.forall(row => ApiFixture.arrayField(row, "latest_samples").length == 1))
    val token = ApiFixture.stringField(page1, "next_page_token")
    assert(token.nonEmpty)

    val page2Resp = server.route(Request.get(s"http://127.0.0.1/v1/hubs/hall/sensors?page_size=2&page_token=$token"))
    assert(page2Resp.statusCode == 200)
    val page2 = ApiFixture.json(page2Resp)
    assert(page2.get("next_page_token").isEmpty)
    val page2Rows = ApiFixture.arrayField(page2, "sensors").map(asJsonObject)
    assert(page2Rows.length == 1)
    val livingRoom = page2Rows.head
    assert(ApiFixture.stringField(livingRoom, "name") == "hubs/hall/sensors/living-room")
    assert(ApiFixture.stringField(livingRoom, "display_name") == "living-room")
    assert(ApiFixture.stringField(livingRoom, "mac") == "A4:C1:38:00:00:03")
    val latest = ApiFixture.arrayField(livingRoom, "latest_samples").map(asJsonObject)
    assert(latest.map(s => ApiFixture.stringField(s, "metric")) == Seq("mijia_temperature_celsius", "mijia_humidity_percent"))
  }

  test("GET /v1/hubs/{hub}/scrapes paginates in descending order with same-started_at tie-breaking across pages") {
    val clock = new MutableClock(ApiFixture.When)
    val ids = new SequenceIds
    val line = ApiFixture.TemperatureLine
    val fetcher = new ScriptedFetcher(
      Reply.text(line),
      Reply.text(line),
      Reply.text(line),
      Reply.text(line),
      Reply.text(line),
    )
    val server = ApiFixture.platform(new MemoryReadingStore(ids), ids, new PrometheusTextParser(), fetcher, clock)
    assert(server.route(ApiFixture.createHubRequest("http://127.0.0.1", "hall")).statusCode == 201)

    val t0 = ApiFixture.When
    val t1 = ApiFixture.When.plusSeconds(60)
    val t2 = ApiFixture.When.plusSeconds(120)
    val scrapeTimes = Vector(t0, t1, t1, t1, t2)
    val createdNames = scrapeTimes.map { instant =>
      clock.set(instant)
      val resp = server.route(Request.post("http://127.0.0.1/v1/hubs/hall:scrape"))
      assert(resp.statusCode == 201)
      ApiFixture.stringField(ApiFixture.json(resp), "name")
    }
    val expectedDescending = createdNames.reverse

    val page1 = ApiFixture.json(server.route(Request.get("http://127.0.0.1/v1/hubs/hall/scrapes?page_size=2")))
    val page1Rows = ApiFixture.arrayField(page1, "scrapes").map(asJsonObject)
    val tok1 = ApiFixture.stringField(page1, "next_page_token")
    assert(tok1.nonEmpty)

    val page2 =
      ApiFixture.json(server.route(Request.get(s"http://127.0.0.1/v1/hubs/hall/scrapes?page_size=2&page_token=$tok1")))
    val page2Rows = ApiFixture.arrayField(page2, "scrapes").map(asJsonObject)
    val tok2 = ApiFixture.stringField(page2, "next_page_token")
    assert(tok2.nonEmpty)

    val page3 =
      ApiFixture.json(server.route(Request.get(s"http://127.0.0.1/v1/hubs/hall/scrapes?page_size=2&page_token=$tok2")))
    val page3Rows = ApiFixture.arrayField(page3, "scrapes").map(asJsonObject)
    assert(page3.get("next_page_token").isEmpty)

    val allRows = (page1Rows ++ page2Rows ++ page3Rows).toVector
    assert(allRows.map(row => ApiFixture.stringField(row, "name")) == expectedDescending)
    assert(page1Rows.length == 2 && page2Rows.length == 2 && page3Rows.length == 1)
    assert(ApiFixture.stringField(page1Rows(1), "started_at") == "2026-12-02T15:01:00Z")
    assert(ApiFixture.stringField(page2Rows(0), "started_at") == "2026-12-02T15:01:00Z")
    assert(ApiFixture.stringField(page2Rows(1), "started_at") == "2026-12-02T15:01:00Z")
    assert(ApiFixture.stringField(page1Rows(1), "name") > ApiFixture.stringField(page2Rows(0), "name"))
    assert(ApiFixture.stringField(page2Rows(0), "name") > ApiFixture.stringField(page2Rows(1), "name"))
  }

  private def asJsonObject(value: JSON.JSONValue): JSON.JSONObject =
    value match
      case obj: JSON.JSONObject => obj
      case _                    => throw IllegalStateException("A list row is not a JSON object.")

  private def rowName(value: JSON.JSONValue): String =
    ApiFixture.stringField(asJsonObject(value), "name")

  private def sampleName(value: JSON.JSONValue): String =
    rowName(value)
