package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.ApiFixture
import com.worxbend.chillmate.platform.Loopback
import com.worxbend.chillmate.platform.MutableClock
import com.worxbend.chillmate.platform.ProblemShape
import com.worxbend.chillmate.platform.Reply
import com.worxbend.chillmate.platform.ScriptedFetcher
import com.worxbend.chillmate.platform.config.ServerConfig
import com.worxbend.chillmate.platform.domain.DeletePolicy
import com.worxbend.chillmate.platform.domain.DeleteResult
import com.worxbend.chillmate.platform.domain.HubId
import com.worxbend.chillmate.platform.domain.IdempotencyClaim
import com.worxbend.chillmate.platform.domain.IdempotencyRequest
import com.worxbend.chillmate.platform.domain.IdempotencyWrite
import com.worxbend.chillmate.platform.domain.SequenceIds
import com.worxbend.chillmate.platform.parse.ExpositionParser
import com.worxbend.chillmate.platform.parse.ParseOutcome
import com.worxbend.chillmate.platform.parse.PrometheusTextParser
import com.worxbend.chillmate.platform.scrape.HubFetchGate
import com.worxbend.chillmate.platform.scrape.HubGate
import com.worxbend.chillmate.platform.scrape.LatestExposition
import com.worxbend.chillmate.platform.scrape.MetricsFetcher
import com.worxbend.chillmate.platform.scrape.ReadBody
import com.worxbend.chillmate.platform.scrape.RetriableHubError
import com.worxbend.chillmate.platform.scrape.ScrapeService
import com.worxbend.chillmate.platform.store.IdempotencyStore
import com.worxbend.chillmate.platform.store.MemoryReadingStore

import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.Arrays
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import wvlet.uni.control.CircuitBreaker
import wvlet.uni.control.Control
import wvlet.uni.control.RateLimiter
import wvlet.uni.http.ContentType
import wvlet.uni.http.HttpContent
import wvlet.uni.http.HttpStatus
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.rx.Ticker
import wvlet.uni.test.UniTest

class IdempotencyTest extends UniTest:
  private val FirstKey = "123e4567-e89b-12d3-a456-426614174001"
  private val SecondKey = "123e4567-e89b-12d3-a456-426614174002"
  private val WaitSeconds = 5L

  test("a failed keyed request frees its key while another keyed request runs") {
    val parser = new BlockingParser
    val ids = new SequenceIds
    val server = ApiFixture.platform(new MemoryReadingStore(ids), ids, parser, TemperatureHub)
    assert(server.route(createHub("hall", None)).statusCode == 201)
    val failed = new AtomicReference[Option[Response]](None)
    val worker = Thread.ofVirtual().start(() => failed.set(Some(server.route(scrapeHall(FirstKey)))))
    try
      assert(parser.entered.await(WaitSeconds, TimeUnit.SECONDS))
      assert(server.route(createHub("attic", Some(SecondKey))).statusCode == 201)
    finally
      parser.release.countDown()
      worker.join(TimeUnit.SECONDS.toMillis(WaitSeconds))
    assert(!worker.isAlive)
    assert(failed.get().map(_.statusCode) == Some(500))
    val retried = server.route(scrapeHall(FirstKey))
    assert(retried.statusCode == 201)
  }

  test("concurrent in-flight request returns 409 ABORTED and replays 201 once the original finishes") {
    val entered = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    val fetches = new AtomicInteger(0)
    val blockingFetcher = new MetricsFetcher:
      def fetch(url: String): ReadBody =
        fetches.incrementAndGet()
        entered.countDown()
        val _ = release.await(WaitSeconds, TimeUnit.SECONDS)
        ReadBody.Text(ApiFixture.TemperatureLine)
    val ids = new SequenceIds
    val store = new MemoryReadingStore(ids)
    val server = ApiFixture.platform(store, ids, new PrometheusTextParser(), blockingFetcher)
    assert(server.route(createHub("hall", None)).statusCode == 201)

    val firstResult = new AtomicReference[Option[Response]](None)
    val worker = Thread.ofVirtual().start(() => firstResult.set(Some(server.route(scrapeHall(FirstKey)))))
    try
      assert(entered.await(WaitSeconds, TimeUnit.SECONDS))
      val inFlight = server.route(scrapeHall(FirstKey))
      ApiFixture.assertProblem(
        inFlight,
        ProblemShape(
          409,
          "ABORTED",
          "aborted",
          "Request aborted",
          "A request with this Idempotency-Key is still running.",
        ),
      )
    finally
      release.countDown()
      worker.join(TimeUnit.SECONDS.toMillis(WaitSeconds))
    assert(!worker.isAlive)

    val completed = firstResult.get().getOrElse(fail("Expected first scrape response."))
    assert(completed.statusCode == 201)
    val replayed = server.route(scrapeHall(FirstKey))
    assert(replayed.statusCode == 201)
    assert(replayed.header("Location") == completed.header("Location"))
    assert(sameBytes(completed, replayed))
    assert(fetches.get() == 1)
  }

  test("201 hub creation replay emits identical status, Content-Type, Location, and body over HTTP") {
    Control.withResource(Loopback.open(TemperatureHub)) { loop =>
      val request = Request
        .post(loop.url("/v1/hubs?hub_id=hall"))
        .withJsonContent("""{"metrics_url":"http://127.0.0.1/metrics"}""")
        .setHeader("Idempotency-Key", FirstKey)
      val first = loop.send(request)
      val replayed = loop.send(request)
      assert(first.statusCode == 201)
      assert(replayed.statusCode == 201)
      assert(first.header("Location") == Some("/v1/hubs/hall"))
      assert(replayed.header("Location") == first.header("Location"))
      assert(mediaType(first).contains("application/json"))
      assert(mediaType(replayed) == mediaType(first))
      assert(replayed.header("Content-Type").exists(_.startsWith("application/json")))
      assert(sameBytes(first, replayed))
      assert(loop.store.listHubs(None, 10).length == 1)
    }
  }

  test("201 scrape replay emits identical response without re-running the scrape") {
    val calls = new AtomicInteger(0)
    val fetcher = new MetricsFetcher:
      def fetch(url: String): ReadBody =
        calls.incrementAndGet()
        ReadBody.Text(ApiFixture.TemperatureLine)
    val ids = new SequenceIds
    val store = new MemoryReadingStore(ids)
    val server = ApiFixture.platform(store, ids, new PrometheusTextParser(), fetcher)
    assert(server.route(createHub("hall", None)).statusCode == 201)

    val first = server.route(scrapeHall(FirstKey))
    val replayed = server.route(scrapeHall(FirstKey))
    assert(first.statusCode == 201)
    assert(replayed.statusCode == 201)
    assert(first.header("Location").exists(_.startsWith("/v1/hubs/hall/scrapes/")))
    assert(replayed.header("Location") == first.header("Location"))
    assert(mediaType(first) == Some("application/json"))
    assert(mediaType(replayed) == Some("application/json"))
    assert(replayed.header("Content-Type") == Some("application/json"))
    assert(sameBytes(first, replayed))
    assert(calls.get() == 1)
    assert(store.listScrapes(HubId.trusted("hall"), None, 10).length == 1)
  }

  test("replayed problem responses keep their Content-Type header and body") {
    val ids = new SequenceIds
    val store = new MemoryReadingStore(ids)
    val server = ApiFixture.platform(store, ids, new PrometheusTextParser(), TemperatureHub)
    assert(server.route(createHub("hall", None)).statusCode == 201)

    val badScrape = Request
      .post("http://127.0.0.1/v1/hubs/hall:scrape?unexpected=1")
      .setHeader("Idempotency-Key", FirstKey)
    val first = server.route(badScrape)
    val replayed = server.route(badScrape)
    val shape =
      ProblemShape(400, "INVALID_ARGUMENT", "invalid-argument", "Invalid argument", "Unknown query parameter unexpected.")
    ApiFixture.assertProblem(first, shape)
    ApiFixture.assertProblem(replayed, shape, matchRequestId = false)
    assert(Problems.isProblem(replayed))
    assert(sameBytes(first, replayed))
  }

  test("createHub replays cached 400 INVALID_ARGUMENT and 409 ALREADY_EXISTS responses identically") {
    val ids = new SequenceIds
    val store = new MemoryReadingStore(ids)
    val server = ApiFixture.platform(store, ids, new PrometheusTextParser(), TemperatureHub)

    val badCreate = Request
      .post("http://127.0.0.1/v1/hubs?hub_id=hall")
      .withJsonContent("{}")
      .setHeader("Idempotency-Key", FirstKey)
    val first400 = server.route(badCreate)
    val replayed400 = server.route(badCreate)
    val shape400 = ProblemShape(400, "INVALID_ARGUMENT", "invalid-argument", "Invalid argument", "metrics_url is required.")
    ApiFixture.assertProblem(first400, shape400)
    ApiFixture.assertProblem(replayed400, shape400, matchRequestId = false)
    assert(sameBytes(first400, replayed400))

    assert(server.route(createHub("hall", None)).statusCode == 201)
    val conflictCreate = createHub("hall", Some(SecondKey))
    val first409 = server.route(conflictCreate)
    val shape409 = ProblemShape(
      409,
      "ALREADY_EXISTS",
      "already-exists",
      "Already exists",
      "A hub with that hub_id already exists.",
    )
    ApiFixture.assertProblem(first409, shape409)

    // Even after deleting hall, replaying SecondKey must still return the original 409 rather than creating the hub.
    assert(server.route(Request.delete("http://127.0.0.1/v1/hubs/hall")).statusCode == 204)
    val replayed409 = server.route(conflictCreate)
    ApiFixture.assertProblem(replayed409, shape409, matchRequestId = false)
    assert(sameBytes(first409, replayed409))
    assert(store.findHub(HubId.trusted("hall")).isEmpty)
  }

  test("Problems.isProblem detects problem media type from contentType when header is absent") {
    val contentOnly = Response(HttpStatus.BadRequest_400)
      .withContent(HttpContent.bytes(ApiFixture.bytes("""{"title":"Bad"}"""), ContentType("application/problem+json")))
    assert(contentOnly.header("Content-Type").isEmpty)
    assert(Problems.isProblem(contentOnly))
    val jsonResponse = Response.ok.withJsonContent("""{"ok":true}""")
    assert(!Problems.isProblem(jsonResponse))
  }

  test("replay attaches non-empty body bytes and handles 201 Location edge cases") {
    val ids = new SequenceIds
    val store = new MemoryReadingStore(ids)
    val server = ApiFixture.platform(store, ids, new PrometheusTextParser(), TemperatureHub)
    val request = createHub("hall", Some(FirstKey))
    val fingerprint = ApiFixture.requestFingerprint(request)
    assert(
      store.claimIdempotency(IdempotencyRequest(FirstKey, fingerprint, ApiFixture.clock.instant())) ==
        IdempotencyClaim.Proceed
    )
    val body = ApiFixture.bytes("""{"name":"hubs/hall","metrics_url":"http://127.0.0.1/metrics"}""")
    store.completeIdempotency(IdempotencyWrite(FirstKey, 201, None, body))

    val replayed = server.route(request)
    assert(replayed.statusCode == 201)
    assert(replayed.header("Location") == Some("/v1/hubs/hall"))
    assert(Arrays.equals(replayed.contentAsBytes.getOrElse(Array.emptyByteArray), body))

    // Edge cases: empty body, non-JSON body, invalid UTF-8, empty/missing name, and non-201 with name never emit Location.
    val edgeCases: Vector[(Int, Option[String], Array[Byte])] = Vector(
      (201, None, Array.emptyByteArray),
      (201, Some("application/json"), ApiFixture.bytes("{}")),
      (201, Some("application/json"), ApiFixture.bytes("""{"name":""}""")),
      (201, Some("application/json"), ApiFixture.bytes("not-json")),
      (201, Some("application/octet-stream"), Array[Byte](0xff.toByte, 0xfe.toByte)),
      (200, Some("application/json"), body),
    )
    edgeCases.zipWithIndex.foreach { case ((status, contentType, payload), idx) =>
      val edgeKey = f"123e4567-e89b-12d3-a456-4266141741$idx%02d"
      val edgeReq = createHub("edge", Some(edgeKey))
      val edgeFp = ApiFixture.requestFingerprint(edgeReq)
      assert(
        store.claimIdempotency(IdempotencyRequest(edgeKey, edgeFp, ApiFixture.clock.instant())) ==
          IdempotencyClaim.Proceed
      )
      store.completeIdempotency(IdempotencyWrite(edgeKey, status, contentType, payload))
      val resp = server.route(edgeReq)
      assert(resp.statusCode == status)
      assert(resp.header("Location").isEmpty)
      assert(Arrays.equals(resp.contentAsBytes.getOrElse(Array.emptyByteArray), payload))
    }
  }

  test("a shed 429 scrape abandons the idempotency key so retry with the same key succeeds after backoff") {
    val ticker = Ticker.manualTicker
    val limiter = RateLimiter.newBuilder
      .withPermitsPerSecond(1.0)
      .withBurstSize(1)
      .withTicker(ticker)
      .build()
    val calls = new AtomicInteger(0)
    val fetcher = new MetricsFetcher:
      def fetch(url: String): ReadBody =
        calls.incrementAndGet()
        ReadBody.Text(ApiFixture.TemperatureLine)
    val ids = new SequenceIds
    val store = new MemoryReadingStore(ids)
    val gate = HubFetchGate(
      HubFetchGate.newGates(),
      hubId => HubGate(HubFetchGate.breakerFor(hubId), limiter),
      RetriableHubError.policy(0, 0, 1),
      fetcher.fetch,
    )
    val scrapes = new ScrapeService(gate, LatestExposition.open, new PrometheusTextParser(), store, ApiFixture.clock, ids)
    val server = new PlatformServer(ServerConfig(0), ApiFixture.clock, ids, store, scrapes)
    assert(server.route(createHub("hall", None)).statusCode == 201)
    assert(server.route(Request.post("http://127.0.0.1/v1/hubs/hall:scrape")).statusCode == 201)

    val shed = server.route(scrapeHall(FirstKey))
    ApiFixture.assertProblem(
      shed,
      ProblemShape(
        429,
        "RESOURCE_EXHAUSTED",
        "resource-exhausted",
        "Resource exhausted",
        "The hub scrape was shed. Retry after a short wait.",
      ),
    )
    assert(shed.header("Retry-After") == Some("1"))

    val _ = ticker.advance(1, TimeUnit.SECONDS)
    val retried = server.route(scrapeHall(FirstKey))
    assert(retried.statusCode == 201)
    assert(retried.header("Location").exists(_.startsWith("/v1/hubs/hall/scrapes/")))
    assert(calls.get() == 2)

    val replayed = server.route(scrapeHall(FirstKey))
    assert(replayed.statusCode == 201)
    assert(replayed.header("Location") == retried.header("Location"))
    assert(sameBytes(retried, replayed))
    assert(calls.get() == 2)
  }

  test("an open breaker 503 scrape abandons the idempotency key so retry with the same key succeeds once recovered") {
    val fetcher = new ScriptedFetcher(Reply.unreachable, Reply.text(ApiFixture.TemperatureLine))
    val ids = new SequenceIds
    val store = new MemoryReadingStore(ids)
    val gates = HubFetchGate.newGates()
    val gate = HubFetchGate(
      gates,
      _ => HubGate(CircuitBreaker.withFailureThreshold(1, 1), RateLimiter.unlimited),
      RetriableHubError.policy(0, 0, 1),
      fetcher.fetch,
    )
    val scrapes = new ScrapeService(gate, LatestExposition.open, new PrometheusTextParser(), store, ApiFixture.clock, ids)
    val server = new PlatformServer(ServerConfig(0), ApiFixture.clock, ids, store, scrapes)
    assert(server.route(createHub("hall", None)).statusCode == 201)

    // First scrape fails upstream and opens the circuit breaker.
    assert(server.route(Request.post("http://127.0.0.1/v1/hubs/hall:scrape")).statusCode == 201)

    // Second scrape hits the open breaker (503) and must release FirstKey.
    val paused = server.route(scrapeHall(FirstKey))
    ApiFixture.assertProblem(
      paused,
      ProblemShape(
        503,
        "UNAVAILABLE",
        "unavailable",
        "Unavailable",
        "The hub scrape is paused after repeated failures.",
      ),
    )

    // Reset the hub gate to simulate breaker recovery, then retry with the same key.
    gates.invalidateAll()
    val retried = server.route(scrapeHall(FirstKey))
    assert(retried.statusCode == 201)
    assert(retried.header("Location").exists(_.startsWith("/v1/hubs/hall/scrapes/")))
    assert(ApiFixture.stringField(ApiFixture.json(retried), "state") == "SUCCEEDED")
  }

  test("Idempotency.snapshot creates a pure write without touching the store and complete/abandonKey mutate explicitly") {
    val ids = new SequenceIds
    val store = new MemoryReadingStore(ids)
    val idempotency = new Idempotency(store, ApiFixture.clock)
    val response = Response.created.withJsonContent("""{"name":"hubs/hall"}""")

    val snap = Idempotency.snapshot(FirstKey, response)
    assert(snap.key == FirstKey)
    assert(snap.status == 201)
    assert(snap.contentType.exists(_.startsWith("application/json")))
    assert(Arrays.equals(snap.body, response.contentAsBytes.getOrElse(Array.emptyByteArray)))
    assert(deprecatedWrite(idempotency, FirstKey, response).status == snap.status)

    val request = createHub("hall", Some(FirstKey))
    val fingerprint = ApiFixture.requestFingerprint(request)
    assert(store.claimIdempotency(IdempotencyRequest(FirstKey, fingerprint, ApiFixture.clock.instant())) == IdempotencyClaim.Proceed)

    idempotency.abandonKey(Some(FirstKey))
    assert(store.claimIdempotency(IdempotencyRequest(FirstKey, fingerprint, ApiFixture.clock.instant())) == IdempotencyClaim.Proceed)

    idempotency.complete(Some(FirstKey), response)
    store.claimIdempotency(IdempotencyRequest(FirstKey, fingerprint, ApiFixture.clock.instant())) match
      case IdempotencyClaim.Replay(status, _, body) =>
        assert(status == 201)
        assert(Arrays.equals(body, snap.body))
      case other => fail(s"Expected Replay, got $other")
  }

  test("invalid Idempotency-Key syntax returns 400 and does not run the endpoint effect") {
    val calls = new AtomicInteger(0)
    val fetcher = new MetricsFetcher:
      def fetch(url: String): ReadBody =
        calls.incrementAndGet()
        ReadBody.Text(ApiFixture.TemperatureLine)
    val ids = new SequenceIds
    val store = new MemoryReadingStore(ids)
    val server = ApiFixture.platform(store, ids, new PrometheusTextParser(), fetcher)

    val badKeys = Vector(
      FirstKey.toUpperCase,
      "not-a-uuid",
      "",
      "123e4567-e89b-12d3-a456-42661417400z",
    )
    badKeys.foreach { badKey =>
      val response = server.route(createHub("hall", Some(badKey)))
      val body = ApiFixture.expectProblem(
        response,
        ProblemShape(
          400,
          "INVALID_ARGUMENT",
          "invalid-argument",
          "Invalid argument",
          "Idempotency-Key must be a lowercase UUID.",
        ),
      )
      assert(ApiFixture.stringField(ApiFixture.firstFieldError(body), "parameter") == "Idempotency-Key")
      assert(ApiFixture.stringField(ApiFixture.firstFieldError(body), "code") == "INVALID_ARGUMENT")
    }
    assert(store.listHubs(None, 10).isEmpty)

    assert(server.route(createHub("hall", None)).statusCode == 201)
    val badScrape = server.route(scrapeHall("UPPER-NOT-UUID"))
    ApiFixture.assertProblem(
      badScrape,
      ProblemShape(
        400,
        "INVALID_ARGUMENT",
        "invalid-argument",
        "Invalid argument",
        "Idempotency-Key must be a lowercase UUID.",
      ),
    )
    assert(calls.get() == 0)
  }

  test("duplicate Idempotency-Key headers return 400 INVALID_ARGUMENT without running the effect") {
    val calls = new AtomicInteger(0)
    val fetcher = new MetricsFetcher:
      def fetch(url: String): ReadBody =
        calls.incrementAndGet()
        ReadBody.Text(ApiFixture.TemperatureLine)
    val ids = new SequenceIds
    val store = new MemoryReadingStore(ids)
    val server = ApiFixture.platform(store, ids, new PrometheusTextParser(), fetcher)

    val duplicateCreate = createHub("hall", None)
      .addHeader("Idempotency-Key", FirstKey)
      .addHeader("Idempotency-Key", SecondKey)
    val createResp = server.route(duplicateCreate)
    val createBody = ApiFixture.expectProblem(
      createResp,
      ProblemShape(
        400,
        "INVALID_ARGUMENT",
        "invalid-argument",
        "Invalid argument",
        "Idempotency-Key must not be repeated.",
      ),
    )
    assert(ApiFixture.stringField(ApiFixture.firstFieldError(createBody), "parameter") == "Idempotency-Key")
    assert(store.listHubs(None, 10).isEmpty)

    assert(server.route(createHub("hall", None)).statusCode == 201)
    val duplicateScrape = Request
      .post("http://127.0.0.1/v1/hubs/hall:scrape")
      .addHeader("Idempotency-Key", FirstKey)
      .addHeader("Idempotency-Key", FirstKey)
    val scrapeResp = server.route(duplicateScrape)
    val scrapeBody = ApiFixture.expectProblem(
      scrapeResp,
      ProblemShape(
        400,
        "INVALID_ARGUMENT",
        "invalid-argument",
        "Invalid argument",
        "Idempotency-Key must not be repeated.",
      ),
    )
    assert(ApiFixture.stringField(ApiFixture.firstFieldError(scrapeBody), "parameter") == "Idempotency-Key")
    assert(calls.get() == 0)
  }

  test("idempotency keys expire after 24 hours and can be reused for a new request") {
    val mutableClock = new MutableClock(ApiFixture.When)
    val ids = new SequenceIds
    val store = new MemoryReadingStore(ids)
    val server = ApiFixture.platform(store, ids, new PrometheusTextParser(), TemperatureHub, mutableClock)

    val created = server.route(createHub("hall", Some(FirstKey)))
    assert(created.statusCode == 201)
    assert(created.header("Location") == Some("/v1/hubs/hall"))

    // 1 second before 24h retention boundary: key is still active (replays same request, rejects different request).
    mutableClock.set(ApiFixture.When.plus(Duration.ofHours(24)).minusSeconds(1))
    val replayed = server.route(createHub("hall", Some(FirstKey)))
    assert(replayed.statusCode == 201)
    assert(sameBytes(created, replayed))

    val reusedTooSoon = server.route(createHub("attic", Some(FirstKey)))
    ApiFixture.assertProblem(
      reusedTooSoon,
      ProblemShape(
        422,
        "IDEMPOTENCY_KEY_REUSED",
        "idempotency-key-reused",
        "Idempotency key reused",
        "Idempotency-Key was reused with a different request.",
      ),
    )

    // At exactly 24h after initial receipt: key has expired and can be claimed for a different request.
    mutableClock.set(ApiFixture.When.plus(Duration.ofHours(24)))
    val afterExpiry = server.route(createHub("attic", Some(FirstKey)))
    assert(afterExpiry.statusCode == 201)
    assert(afterExpiry.header("Location") == Some("/v1/hubs/attic"))
    assert(store.listHubs(None, 10).map(_.id.value) == Vector("attic", "hall"))
  }

  test("interrupted keyed request abandons key, restores interrupt status, and suppresses cleanup failure") {
    val ids = new SequenceIds
    val store = new MemoryReadingStore(ids)
    val idempotency = new Idempotency(store, ApiFixture.clock)
    val primary = new InterruptedException("request interrupted")
    val request = createHub("hall", Some(FirstKey))

    val caught = new AtomicReference[Throwable]()
    val interruptedAfter = new AtomicBoolean(false)
    val worker = new Thread(() => {
      try
        val _ = idempotency.withKey(request, "req-int-1")(_ => throw primary)
      catch
        case err: Throwable =>
          interruptedAfter.set(Thread.currentThread().isInterrupted)
          caught.set(err)
    })
    worker.start()
    worker.join(TimeUnit.SECONDS.toMillis(WaitSeconds))
    assert(!worker.isAlive)
    assert(caught.get() eq primary)
    assert(interruptedAfter.get())

    // Key was abandoned, so a retry proceeds rather than returning 409 ABORTED.
    val retried = idempotency.withKey(request, "req-int-2") { key =>
      assert(key == Some(FirstKey))
      Response.created
    }
    assert(retried.statusCode == 201)

    // Secondary NonFatal failure during abandon is attached as suppressed while interrupt status is still restored.
    val cleanupFailure = new IllegalStateException("abandon failed")
    val failingAbandonStore = new FailingAbandonStore(new MemoryReadingStore(new SequenceIds), cleanupFailure)
    val failingIdempotency = new Idempotency(failingAbandonStore, ApiFixture.clock)
    val primaryWithCleanup = new InterruptedException("interrupted with failing cleanup")
    val caughtCleanup = new AtomicReference[Throwable]()
    val interruptedAfterCleanup = new AtomicBoolean(false)
    val cleanupWorker = new Thread(() => {
      try
        val _ = failingIdempotency.withKey(request, "req-int-3")(_ => throw primaryWithCleanup)
      catch
        case err: Throwable =>
          interruptedAfterCleanup.set(Thread.currentThread().isInterrupted)
          caughtCleanup.set(err)
    })
    cleanupWorker.start()
    cleanupWorker.join(TimeUnit.SECONDS.toMillis(WaitSeconds))
    assert(!cleanupWorker.isAlive)
    assert(caughtCleanup.get() eq primaryWithCleanup)
    assert(interruptedAfterCleanup.get())
    assert(caughtCleanup.get().getSuppressed.toVector == Vector(cleanupFailure))

    // NonFatal failure during effect also suppresses NonFatal abandon failure without masking the primary error.
    val nonFatalPrimary = new IllegalStateException("effect failed")
    val nonFatalAbandonErr = new RuntimeException("abandon also failed")
    val nonFatalStore = new FailingAbandonStore(new MemoryReadingStore(new SequenceIds), nonFatalAbandonErr)
    val nonFatalIdempotency = new Idempotency(nonFatalStore, ApiFixture.clock)
    val caughtNonFatal = intercept[IllegalStateException] {
      val _ = nonFatalIdempotency.withKey(request, "req-nonfatal-1")(_ => throw nonFatalPrimary)
    }
    assert(caughtNonFatal eq nonFatalPrimary)
    assert(caughtNonFatal.getSuppressed.toVector == Vector(nonFatalAbandonErr))
  }

  test("guardWithAbandon clears interrupt during abandonIdempotency and restores it on InterruptedException and NonFatal failures") {
    val request = createHub("hall", Some(FirstKey))

    def observeAbandon(primary: Throwable, requestId: String): Unit =
      val backing = new MemoryReadingStore(new SequenceIds)
      val abandonCalls = new AtomicInteger(0)
      val abandonInterrupted = new AtomicBoolean(true)
      val observingStore = new IdempotencyStore:
        def claimIdempotency(req: IdempotencyRequest): IdempotencyClaim = backing.claimIdempotency(req)
        def abandonIdempotency(key: String): Unit =
          val _ = abandonCalls.incrementAndGet()
          abandonInterrupted.set(Thread.currentThread().isInterrupted)
          backing.abandonIdempotency(key)
        def completeIdempotency(write: IdempotencyWrite): Unit = backing.completeIdempotency(write)
      val idempotency = new Idempotency(observingStore, ApiFixture.clock)
      val caught = new AtomicReference[Throwable]()
      val interruptedAfter = new AtomicBoolean(false)
      val worker = new Thread(() => {
        try
          val _ = idempotency.withKey(request, requestId) { _ =>
            Thread.currentThread().interrupt()
            throw primary
          }
        catch
          case err: Throwable =>
            interruptedAfter.set(Thread.currentThread().isInterrupted)
            caught.set(err)
      })
      worker.start()
      worker.join(TimeUnit.SECONDS.toMillis(WaitSeconds))
      assert(!worker.isAlive)
      assert(caught.get() eq primary)
      assert(abandonCalls.get() == 1)
      assert(!abandonInterrupted.get())
      assert(interruptedAfter.get())
      val retried = idempotency.withKey(request, s"$requestId-retry")(_ => Response.created)
      assert(retried.statusCode == 201)

    observeAbandon(new InterruptedException("pre-interrupted failure"), "req-int-pre")
    observeAbandon(new IllegalStateException("nonfatal while interrupted"), "req-nonfatal-pre")
  }

  test("scrapeHub applies idempotency before hub lookup for replay after deletion, reuse, malformed key, and 404 caching") {
    val calls = new AtomicInteger(0)
    val fetcher = new MetricsFetcher:
      def fetch(url: String): ReadBody =
        calls.incrementAndGet()
        ReadBody.Text(ApiFixture.TemperatureLine)
    val ids = new SequenceIds
    val store = new MemoryReadingStore(ids)
    val server = ApiFixture.platform(store, ids, new PrometheusTextParser(), fetcher)

    assert(server.route(createHub("hall", None)).statusCode == 201)
    val scraped = server.route(scrapeHall(FirstKey))
    assert(scraped.statusCode == 201)
    assert(calls.get() == 1)

    // Delete the hub; replaying the completed scrape key must still replay the original 201.
    assert(server.route(Request.delete("http://127.0.0.1/v1/hubs/hall?force=true")).statusCode == 204)
    val replayedAfterDelete = server.route(scrapeHall(FirstKey))
    assert(replayedAfterDelete.statusCode == 201)
    assert(replayedAfterDelete.header("Location") == scraped.header("Location"))
    assert(sameBytes(scraped, replayedAfterDelete))
    assert(calls.get() == 1)

    // Reusing FirstKey against a missing hub must return 422 IDEMPOTENCY_KEY_REUSED, not 404.
    val reusedOnMissing = server.route(
      Request.post("http://127.0.0.1/v1/hubs/missing:scrape").setHeader("Idempotency-Key", FirstKey)
    )
    ApiFixture.assertProblem(
      reusedOnMissing,
      ProblemShape(
        422,
        "IDEMPOTENCY_KEY_REUSED",
        "idempotency-key-reused",
        "Idempotency key reused",
        "Idempotency-Key was reused with a different request.",
      ),
    )

    // Malformed Idempotency-Key against a missing hub must return 400 INVALID_ARGUMENT, not 404.
    val malformedOnMissing = server.route(
      Request.post("http://127.0.0.1/v1/hubs/missing:scrape").setHeader("Idempotency-Key", "NOT-A-UUID")
    )
    val malformedBody = ApiFixture.expectProblem(
      malformedOnMissing,
      ProblemShape(
        400,
        "INVALID_ARGUMENT",
        "invalid-argument",
        "Invalid argument",
        "Idempotency-Key must be a lowercase UUID.",
      ),
    )
    assert(ApiFixture.stringField(ApiFixture.firstFieldError(malformedBody), "parameter") == "Idempotency-Key")

    // Fresh key against a missing hub records the 404 and replays it even if the hub is later created.
    val missingScrape = Request.post("http://127.0.0.1/v1/hubs/ghost:scrape").setHeader("Idempotency-Key", SecondKey)
    val firstMissing = server.route(missingScrape)
    val notFound = ProblemShape(404, "NOT_FOUND", "not-found", "Not found", "The resource does not exist.")
    ApiFixture.assertProblem(firstMissing, notFound)

    assert(server.route(createHub("ghost", None)).statusCode == 201)
    val replayedMissing = server.route(missingScrape)
    ApiFixture.assertProblem(replayedMissing, notFound, matchRequestId = false)
    assert(sameBytes(firstMissing, replayedMissing))
    assert(calls.get() == 1)
  }

  test("scrapeHub returns 404, caches it under Idempotency-Key, and leaves no orphans when hub is deleted mid-scrape") {
    val ids = new SequenceIds
    val store = new MemoryReadingStore(ids)
    val hall = HubId.trusted("hall")
    val fetches = new AtomicInteger(0)
    val deletingFetcher = new MetricsFetcher:
      def fetch(url: String): ReadBody =
        fetches.incrementAndGet()
        assert(store.deleteHub(hall, DeletePolicy.Cascade) == DeleteResult.Deleted)
        ReadBody.Text(ApiFixture.TemperatureLine)
    val scrapes = new ScrapeService(
      ApiFixture.openGate(deletingFetcher.fetch),
      LatestExposition.open,
      new PrometheusTextParser(),
      store,
      ApiFixture.clock,
      ids,
    )
    val server = new PlatformServer(ServerConfig(0), ApiFixture.clock, ids, store, scrapes)
    val notFound = ProblemShape(404, "NOT_FOUND", "not-found", "Not found", "The resource does not exist.")

    // With Idempotency-Key: concurrent delete during fetch yields 404, no orphans, no cached exposition, and replays 404.
    assert(server.route(createHub("hall", None)).statusCode == 201)
    val first = server.route(scrapeHall(FirstKey))
    ApiFixture.assertProblem(first, notFound)
    assert(fetches.get() == 1)
    assert(store.listSensors(hall, None, 10).isEmpty)
    assert(store.listScrapes(hall, None, 10).isEmpty)
    assert(scrapes.lastExposition(hall).isEmpty)

    assert(server.route(createHub("hall", None)).statusCode == 201)
    val replayed = server.route(scrapeHall(FirstKey))
    ApiFixture.assertProblem(replayed, notFound, matchRequestId = false)
    assert(sameBytes(first, replayed))
    assert(fetches.get() == 1)

    // Without Idempotency-Key: concurrent delete during fetch also returns 404 and leaves no orphans.
    val unkeyed = server.route(Request.post("http://127.0.0.1/v1/hubs/hall:scrape"))
    ApiFixture.assertProblem(unkeyed, notFound)
    assert(fetches.get() == 2)
    assert(store.listSensors(hall, None, 10).isEmpty)
    assert(store.listScrapes(hall, None, 10).isEmpty)
    assert(scrapes.lastExposition(hall).isEmpty)
  }

  test("Idempotency normalizes %3A and absolute-form paths in fingerprint so canonical retries replay") {
    val calls = new AtomicInteger(0)
    val fetcher = new MetricsFetcher:
      def fetch(url: String): ReadBody =
        calls.incrementAndGet()
        ReadBody.Text(ApiFixture.TemperatureLine)
    val ids = new SequenceIds
    val store = new MemoryReadingStore(ids)
    val server = ApiFixture.platform(store, ids, new PrometheusTextParser(), fetcher)
    assert(server.route(createHub("hall", None)).statusCode == 201)

    val first = server.route(Request.post("http://127.0.0.1/v1/hubs/hall:scrape").setHeader("Idempotency-Key", FirstKey))
    assert(first.statusCode == 201)
    assert(calls.get() == 1)

    val variants = Vector(
      Request.post("http://127.0.0.1/v1/hubs/hall%3Ascrape").setHeader("Idempotency-Key", FirstKey),
      Request.post("/v1/hubs/hall%3ascrape").setHeader("Idempotency-Key", FirstKey),
      Request.post("HTTP://127.0.0.1:8080/v1/hubs/hall:scrape").setHeader("Idempotency-Key", FirstKey),
    )
    variants.foreach { retry =>
      val replayed = server.route(retry)
      assert(replayed.statusCode == 201)
      assert(replayed.header("Location") == first.header("Location"))
      assert(sameBytes(first, replayed))
    }
    assert(calls.get() == 1)

    // Reverse direction: initial %3A-encoded scrape replays when retried with canonical :scrape path.
    val encodedFirst = server.route(Request.post("http://127.0.0.1/v1/hubs/hall%3Ascrape").setHeader("Idempotency-Key", SecondKey))
    assert(encodedFirst.statusCode == 201)
    assert(calls.get() == 2)
    val canonicalReplay = server.route(Request.post("http://127.0.0.1/v1/hubs/hall:scrape").setHeader("Idempotency-Key", SecondKey))
    assert(canonicalReplay.statusCode == 201)
    assert(canonicalReplay.header("Location") == encodedFirst.header("Location"))
    assert(sameBytes(encodedFirst, canonicalReplay))
    assert(calls.get() == 2)
  }

  test("Idempotency checks key syntax before body size, rejects >4096 bytes before claiming, and buffers StreamContent") {
    final class CountingStream(bytes: Array[Byte]) extends FilterInputStream(new ByteArrayInputStream(bytes)):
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

    val ids = new SequenceIds
    val store = new MemoryReadingStore(ids)
    val claims = new AtomicInteger(0)
    val observingStore = new IdempotencyStore:
      def claimIdempotency(request: IdempotencyRequest): IdempotencyClaim =
        val _ = claims.incrementAndGet()
        store.claimIdempotency(request)
      def abandonIdempotency(key: String): Unit = store.abandonIdempotency(key)
      def completeIdempotency(write: IdempotencyWrite): Unit = store.completeIdempotency(write)
    val idempotency = new Idempotency(observingStore, ApiFixture.clock)

    // Invalid key returns 400 before reading the stream or claiming.
    val unreadStream = new CountingStream(Array.fill[Byte](8192)('z'.toByte))
    val badKeyReq = Request
      .post("http://127.0.0.1/v1/hubs?hub_id=hall")
      .setHeader("Idempotency-Key", "NOT-A-UUID")
      .withContent(HttpContent.stream(unreadStream, -1L, Some(ContentType.ApplicationJson)))
    assert(idempotency.withKeyOutcome(badKeyReq, "req-bad-key")((_, _) => fail("should not run")).statusCode == 400)
    assert(unreadStream.bytesRead.get() == 0)
    assert(claims.get() == 0)

    // Valid key with oversized StreamContent returns 413 after reading at most MaxRequestBodyBytes + 1, closes stream, and does not claim.
    val overStream = new CountingStream(Array.fill[Byte](16_384)('a'.toByte))
    val overReq = Request
      .post("http://127.0.0.1/v1/hubs?hub_id=hall")
      .setHeader("Idempotency-Key", FirstKey)
      .withContent(HttpContent.stream(overStream, -1L, Some(ContentType.ApplicationJson)))
    val payloadResp = idempotency.withKeyOutcome(overReq, "req-over")((_, _) => fail("should not run"))
    ApiFixture.assertProblem(
      payloadResp,
      ProblemShape(
        413,
        "PAYLOAD_TOO_LARGE",
        "payload-too-large",
        "Payload too large",
        "The request body must be at most 4096 bytes.",
      ),
      requireNoStore = false,
    )
    assert(overStream.bytesRead.get() == JsonBodyReader.MaxRequestBodyBytes + 1)
    assert(overStream.closed.get())
    assert(claims.get() == 0)

    // Valid key with single-use StreamContent on createHub and scrapeHub works cleanly and replays.
    val server = ApiFixture.platform(store, ids, new PrometheusTextParser(), TemperatureHub)
    val createBytes = """{"metrics_url":"http://127.0.0.1/metrics"}""".getBytes(StandardCharsets.UTF_8)
    val createStream = new CountingStream(createBytes)
    val createStreamReq = Request
      .post("http://127.0.0.1/v1/hubs?hub_id=hall")
      .setHeader("Idempotency-Key", FirstKey)
      .withContent(HttpContent.stream(createStream, -1L, Some(ContentType.ApplicationJson)))
    val created = server.route(createStreamReq)
    assert(created.statusCode == 201)
    assert(createStream.closed.get())
    assert(createStream.bytesRead.get() == createBytes.length)
    val replayedCreate = server.route(createHub("hall", Some(FirstKey)))
    assert(replayedCreate.statusCode == 201)
    assert(sameBytes(created, replayedCreate))

    val scrapeStream = new CountingStream("{}".getBytes(StandardCharsets.UTF_8))
    val scrapeStreamReq = Request
      .post("http://127.0.0.1/v1/hubs/hall:scrape")
      .setHeader("Idempotency-Key", SecondKey)
      .withContent(HttpContent.stream(scrapeStream, -1L, Some(ContentType.ApplicationJson)))
    val scraped = server.route(scrapeStreamReq)
    assert(scraped.statusCode == 201)
    assert(scrapeStream.closed.get())
    assert(scrapeStream.bytesRead.get() == 2)
  }

  test("Idempotency.withKeyOutcome settles Cache, Release, and Persisted outcomes deterministically") {
    val ids = new SequenceIds
    val store = new MemoryReadingStore(ids)
    val idempotency = new Idempotency(store, ApiFixture.clock)

    // Release abandons key so the next call runs again.
    val releaseReq = createHub("rel", Some(FirstKey))
    val releaseRuns = new AtomicInteger(0)
    val released = idempotency.withKeyOutcome(releaseReq, "req-rel-1") { (_, _) =>
      val _ = releaseRuns.incrementAndGet()
      KeyOutcome.Release(Problems.shed("req-rel-1"))
    }
    assert(released.statusCode == 429)
    val cached = idempotency.withKeyOutcome(releaseReq, "req-rel-2") { (_, _) =>
      val _ = releaseRuns.incrementAndGet()
      KeyOutcome.Cache(Problems.notFound("req-rel-2"))
    }
    assert(cached.statusCode == 404)
    assert(releaseRuns.get() == 2)

    // Cache completes key so the next call replays without running effect.
    val replayed = idempotency.withKeyOutcome(releaseReq, "req-rel-3") { (_, _) =>
      fail("Cached outcome should replay without invoking effect.")
    }
    assert(replayed.statusCode == 404)
    assert(sameBytes(cached, replayed))
  }

  test("KeyOutcome.Release abandons at most once on cleanup failure and avoids self-suppression") {
    val releaseFailure = new IllegalStateException("release abandon failed")
    val releaseStore = new FailingAbandonStore(new MemoryReadingStore(new SequenceIds), releaseFailure)
    val releaseIdempotency = new Idempotency(releaseStore, ApiFixture.clock)
    val releaseReq = createHub("rel-fail", Some(FirstKey))
    val shedOutcome = KeyOutcome.Release(Problems.shed("req-rel-fail"))
    val caughtRelease = intercept[IllegalStateException] {
      val _ = releaseIdempotency.withKeyOutcome(releaseReq, "req-rel-fail")((_, _) => shedOutcome)
    }
    assert(caughtRelease eq releaseFailure)
    assert(caughtRelease.getSuppressed.isEmpty)
    assert(releaseStore.abandonCalls.get() == 1)

    // Same exception instance thrown by action and abandonOnFailure must not trigger self-suppression.
    val sharedFailure = new IllegalStateException("shared store failure")
    val sharedStore = new FailingAbandonStore(new MemoryReadingStore(new SequenceIds), sharedFailure)
    val sharedIdempotency = new Idempotency(sharedStore, ApiFixture.clock)
    val sharedReq = createHub("shared-fail", Some(SecondKey))
    val caughtShared = intercept[IllegalStateException] {
      val _ = sharedIdempotency.withKeyOutcome(sharedReq, "req-shared-fail")((_, _) => throw sharedFailure)
    }
    assert(caughtShared eq sharedFailure)
    assert(caughtShared.getSuppressed.isEmpty)
    assert(sharedStore.abandonCalls.get() == 1)

    // KeyOutcome.Cache abandons the key once if completeIdempotency throws so a retry can proceed.
    val cacheFailure = new IllegalStateException("complete failed")
    val baseCacheStore = new MemoryReadingStore(new SequenceIds)
    val cacheAbandons = new AtomicInteger(0)
    val failingCacheStore = new IdempotencyStore:
      def claimIdempotency(request: IdempotencyRequest): IdempotencyClaim = baseCacheStore.claimIdempotency(request)
      def abandonIdempotency(key: String): Unit =
        val _ = cacheAbandons.incrementAndGet()
        baseCacheStore.abandonIdempotency(key)
      def completeIdempotency(write: IdempotencyWrite): Unit = throw cacheFailure
    val cacheIdempotency = new Idempotency(failingCacheStore, ApiFixture.clock)
    val cacheReq = createHub("cache-fail", Some(FirstKey))
    val notFoundOutcome = KeyOutcome.Cache(Problems.notFound("req-cache-fail"))
    val caughtCache = intercept[IllegalStateException] {
      val _ = cacheIdempotency.withKeyOutcome(cacheReq, "req-cache-fail")((_, _) => notFoundOutcome)
    }
    assert(caughtCache eq cacheFailure)
    assert(cacheAbandons.get() == 1)
    val cacheFp = ApiFixture.requestFingerprint(cacheReq)
    assert(
      baseCacheStore.claimIdempotency(IdempotencyRequest(FirstKey, cacheFp, ApiFixture.clock.instant())) ==
        IdempotencyClaim.Proceed
    )
  }

  @scala.annotation.nowarn("cat=deprecation")
  private def deprecatedWrite(idempotency: Idempotency, key: String, response: Response): IdempotencyWrite =
    idempotency.write(key, response)

  private def mediaType(response: Response): Option[String] =
    response.header("Content-Type").orElse(response.contentType.map(ContentType.value))

  private def sameBytes(left: Response, right: Response): Boolean =
    val a = left.contentAsBytes.getOrElse(Array.emptyByteArray)
    val b = right.contentAsBytes.getOrElse(Array.emptyByteArray)
    a.nonEmpty && Arrays.equals(a, b)

  private def createHub(id: String, key: Option[String]): Request =
    ApiFixture.createHubRequest("http://127.0.0.1", id, idempotencyKey = key)

  private def scrapeHall(key: String): Request =
    Request.post("http://127.0.0.1/v1/hubs/hall:scrape").setHeader("Idempotency-Key", key)

  /** Blocks the first parse until released, then fails it. Later parses use the real parser. */
  private final class BlockingParser extends ExpositionParser:
    val entered: CountDownLatch = new CountDownLatch(1)
    val release: CountDownLatch = new CountDownLatch(1)
    private val first = new AtomicBoolean(true)

    def parse(body: String): ParseOutcome =
      if first.getAndSet(false) then
        entered.countDown()
        release.await(WaitSeconds, TimeUnit.SECONDS)
        throw new IllegalStateException("parser failed")
      else PrometheusTextParser().parse(body)

  private object TemperatureHub extends MetricsFetcher:
    def fetch(url: String): ReadBody = ReadBody.Text(ApiFixture.TemperatureLine)

  private final class FailingAbandonStore(delegate: IdempotencyStore, failure: Throwable) extends IdempotencyStore:
    val abandonCalls: AtomicInteger = new AtomicInteger(0)
    def claimIdempotency(request: IdempotencyRequest): IdempotencyClaim = delegate.claimIdempotency(request)
    def abandonIdempotency(key: String): Unit =
      val _ = abandonCalls.incrementAndGet()
      throw failure
    def completeIdempotency(write: IdempotencyWrite): Unit = delegate.completeIdempotency(write)
