package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.ApiFixture
import com.worxbend.chillmate.platform.Loopback
import com.worxbend.chillmate.platform.ProblemShape
import com.worxbend.chillmate.platform.Reply
import com.worxbend.chillmate.platform.ScriptedFetcher
import com.worxbend.chillmate.platform.config.ServerConfig
import com.worxbend.chillmate.platform.domain.HubId
import com.worxbend.chillmate.platform.domain.IdempotencyClaim
import com.worxbend.chillmate.platform.domain.IdempotencyRequest
import com.worxbend.chillmate.platform.domain.IdempotencyWrite
import com.worxbend.chillmate.platform.domain.RequestFingerprint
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
import com.worxbend.chillmate.platform.store.MemoryReadingStore

import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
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
    assert(parser.entered.await(WaitSeconds, TimeUnit.SECONDS))
    assert(server.route(createHub("attic", Some(SecondKey))).statusCode == 201)
    parser.release.countDown()
    worker.join()
    assert(failed.get().map(_.statusCode) == Some(500))
    val retried = server.route(scrapeHall(FirstKey))
    assert(retried.statusCode == 201)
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
    ApiFixture.expectProblem(first, shape)
    ApiFixture.expectProblem(replayed, shape)
    assert(Problems.isProblem(replayed))
    assert(sameBytes(first, replayed))
  }

  test("Problems.isProblem detects problem media type from contentType when header is absent") {
    val contentOnly = Response(HttpStatus.BadRequest_400)
      .withContent(HttpContent.bytes(ApiFixture.bytes("""{"title":"Bad"}"""), ContentType("application/problem+json")))
    assert(contentOnly.header("Content-Type").isEmpty)
    assert(Problems.isProblem(contentOnly))
    val jsonResponse = Response.ok.withJsonContent("""{"ok":true}""")
    assert(!Problems.isProblem(jsonResponse))
  }

  test("replay attaches non-empty body bytes and restores 201 Location even when stored contentType is None") {
    val ids = new SequenceIds
    val store = new MemoryReadingStore(ids)
    val server = ApiFixture.platform(store, ids, new PrometheusTextParser(), TemperatureHub)
    val request = createHub("hall", Some(FirstKey))
    val digest = MessageDigest.getInstance("SHA-256").digest(request.content.toContentBytes)
    val fingerprint = RequestFingerprint(request.method.name, request.path, request.query.getOrElse(""), digest)
    store.claimIdempotency(IdempotencyRequest(FirstKey, fingerprint, ApiFixture.clock.instant()))
    val body = ApiFixture.bytes("""{"name":"hubs/hall","metrics_url":"http://127.0.0.1/metrics"}""")
    store.completeIdempotency(IdempotencyWrite(FirstKey, 201, None, body))

    val replayed = server.route(request)
    assert(replayed.statusCode == 201)
    assert(replayed.header("Location") == Some("/v1/hubs/hall"))
    assert(Arrays.equals(replayed.contentAsBytes.getOrElse(Array.emptyByteArray), body))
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
    ApiFixture.expectProblem(
      shed,
      ProblemShape(
        429,
        "RESOURCE_EXHAUSTED",
        "resource-exhausted",
        "Resource exhausted",
        "The hub scrape was shed. Retry after a short wait.",
      ),
    )

    ticker.advance(1, TimeUnit.SECONDS)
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
    ApiFixture.expectProblem(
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
    assert(idempotency.write(FirstKey, response).status == snap.status)

    val request = createHub("hall", Some(FirstKey))
    val digest = MessageDigest.getInstance("SHA-256").digest(request.content.toContentBytes)
    val fingerprint = RequestFingerprint(request.method.name, request.path, request.query.getOrElse(""), digest)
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
    ApiFixture.expectProblem(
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

  test("idempotency keys expire after 24 hours and can be reused for a new request") {
    val now = new AtomicReference[Instant](ApiFixture.When)
    val mutableClock = new Clock:
      override def getZone: ZoneId = ZoneOffset.UTC
      override def withZone(zone: ZoneId): Clock = this
      override def instant(): Instant = now.get()

    val ids = new SequenceIds
    val store = new MemoryReadingStore(ids)
    val scrapes =
      new ScrapeService(ApiFixture.openGate(TemperatureHub.fetch), LatestExposition.open, new PrometheusTextParser(), store, mutableClock, ids)
    val server = new PlatformServer(ServerConfig(0), mutableClock, ids, store, scrapes)

    val created = server.route(createHub("hall", Some(FirstKey)))
    assert(created.statusCode == 201)
    assert(created.header("Location") == Some("/v1/hubs/hall"))

    // 1 second before 24h retention boundary: key is still active (replays same request, rejects different request).
    now.set(ApiFixture.When.plus(Duration.ofHours(24)).minusSeconds(1))
    val replayed = server.route(createHub("hall", Some(FirstKey)))
    assert(replayed.statusCode == 201)
    assert(sameBytes(created, replayed))

    val reusedTooSoon = server.route(createHub("attic", Some(FirstKey)))
    ApiFixture.expectProblem(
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
    now.set(ApiFixture.When.plus(Duration.ofHours(24)))
    val afterExpiry = server.route(createHub("attic", Some(FirstKey)))
    assert(afterExpiry.statusCode == 201)
    assert(afterExpiry.header("Location") == Some("/v1/hubs/attic"))
    assert(store.listHubs(None, 10).map(_.id.value) == Vector("attic", "hall"))
  }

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
