package com.worxbend.chillmate.platform.scrape

import com.worxbend.chillmate.platform.ApiFixture
import com.worxbend.chillmate.platform.domain.HubId
import com.worxbend.chillmate.platform.domain.HubRecord
import com.worxbend.chillmate.platform.domain.IdempotencyWrite
import com.worxbend.chillmate.platform.domain.ScrapeCommit
import com.worxbend.chillmate.platform.domain.ScrapeFailure
import com.worxbend.chillmate.platform.domain.ScrapeOutcome
import com.worxbend.chillmate.platform.domain.ScrapePlan
import com.worxbend.chillmate.platform.domain.ScrapeRecord
import com.worxbend.chillmate.platform.domain.SequenceIds
import com.worxbend.chillmate.platform.parse.PrometheusTextParser
import com.worxbend.chillmate.platform.store.MemoryReadingStore
import com.worxbend.chillmate.platform.store.ScrapeStore

import wvlet.uni.control.CircuitBreaker
import wvlet.uni.control.RateLimiter
import wvlet.uni.control.cache.Cache
import wvlet.uni.http.HttpException
import wvlet.uni.http.HttpMaxRetryException
import wvlet.uni.http.HttpStatus
import wvlet.uni.http.Response
import wvlet.uni.rx.Ticker
import wvlet.uni.test.UniTest

import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class ScrapeServiceTest extends UniTest:
  private val HubUrl = "http://hub/metrics"
  private val Hub = HubId.trusted("living-room")

  test("a cached exposition expires and a miss is not a stored zero") {
    val ticker = Ticker.manualTicker
    val cache = Cache.newBuilder
      .withMaximumSize(2L)
      .withExpirationAfterWrite(30, TimeUnit.SECONDS)
      .withTicker(ticker)
      .build[String, String]()
    val latest = LatestExposition(cache)
    assert(latest.recall("missing").isEmpty)
    latest.remember("hub", "temp 1")
    assert(latest.recall("hub") == Some("temp 1"))
    val _ = ticker.advance(31, TimeUnit.SECONDS)
    assert(latest.recall("hub").isEmpty)
  }

  test("a shed does not store another scrape") {
    val calls = new AtomicInteger(0)
    val ids = SequenceIds()
    val store = MemoryReadingStore(ids)
    assert(store.insertHub(sampleHub, None).isRight)
    val ticker = Ticker.manualTicker
    val fetcher = new MetricsFetcher:
      def fetch(url: String): ReadBody =
        calls.incrementAndGet()
        ReadBody.Text("nope\n")
    val service = deterministicService(fetcher, store, ids, ticker)
    service.scrape(sampleHub, None) match
      case ScrapeAttempt.Stored(_) => ()
      case other                    => fail(s"Expected Stored, got $other.")
    assert(service.scrape(sampleHub, None) == ScrapeAttempt.Shed)
    assert(calls.get() == 1)
    assert(store.listScrapes(Hub, None, 10).length == 1)
    assert(service.lastExposition(Hub) == Some("nope\n"))

    val _ = ticker.advance(1, TimeUnit.SECONDS)
    service.scrape(sampleHub, None) match
      case ScrapeAttempt.Stored(_) => ()
      case other                    => fail(s"Expected Stored after permit refill, got $other.")
    assert(calls.get() == 2)
    assert(store.listScrapes(Hub, None, 10).length == 2)
  }

  test("an unreachable hub is stored once and is not cached") {
    val calls = new AtomicInteger(0)
    val ids = SequenceIds()
    val store = MemoryReadingStore(ids)
    assert(store.insertHub(sampleHub, None).isRight)
    val ticker = Ticker.manualTicker
    val fetcher = new MetricsFetcher:
      def fetch(url: String): ReadBody =
        calls.incrementAndGet()
        throw new IOException("down")
    val service = deterministicService(fetcher, store, ids, ticker)
    service.scrape(sampleHub, None) match
      case ScrapeAttempt.Stored(record) =>
        assert(record.outcome == ScrapeOutcome.Failed(ScrapeFailure.UpstreamUnavailable, None))
      case other => fail(s"Expected Stored, got $other.")
    assert(calls.get() == 2)
    assert(service.lastExposition(Hub).isEmpty)
    assert(store.listScrapes(Hub, None, 10).length == 1)
  }

  test("ScrapeService records identical finished and observed instants from a single clock read") {
    val ticks = new AtomicLong(1000L)
    val tickingClock = new Clock:
      override def getZone: ZoneId = ZoneOffset.UTC
      override def withZone(zone: ZoneId): Clock = this
      override def instant(): Instant = Instant.ofEpochMilli(ticks.getAndIncrement())

    val ids = SequenceIds()
    val store = MemoryReadingStore(ids)
    assert(store.insertHub(sampleHub, None).isRight)
    val gate = gated(
      0,
      RateLimiter.unlimited,
      CircuitBreaker.withFailureThreshold(5, 10),
      _ => ReadBody.Text(ApiFixture.LivingRoom),
    )
    val service = new ScrapeService(gate, LatestExposition.open, PrometheusTextParser(), store, tickingClock, ids)

    service.scrape(sampleHub, None) match
      case ScrapeAttempt.Stored(record) =>
        assert(record.startedAt == Instant.ofEpochMilli(1000L))
        assert(record.finishedAt == Instant.ofEpochMilli(1001L))
        assert(ticks.get() == 1002L)
        val sensors = store.listSensors(Hub, None, 10)
        assert(sensors.size == 1)
        val samples = store.latestSamples(Hub, sensors.head.sensorId)
        assert(samples.nonEmpty)
        assert(samples.forall(_.observedAt == record.finishedAt))
      case other => fail(s"Expected Stored, got $other.")
  }

  test("ScrapeService returns MissingHub without caching exposition when hub is absent at commit") {
    val ids = SequenceIds()
    val store = MemoryReadingStore(ids)
    val gate = gated(
      0,
      RateLimiter.unlimited,
      CircuitBreaker.withFailureThreshold(5, 10),
      _ => ReadBody.Text(ApiFixture.LivingRoom),
    )
    val service = new ScrapeService(gate, LatestExposition.open, PrometheusTextParser(), store, fixedClock, ids)

    assert(service.scrape(sampleHub, None) == ScrapeAttempt.MissingHub)
    assert(service.lastExposition(Hub).isEmpty)
    assert(store.listSensors(Hub, None, 10).isEmpty)
    assert(store.listScrapes(Hub, None, 10).isEmpty)
  }

  test("ScrapeService preserves prior lastExposition across subsequent failed, shed, and open scrapes") {
    val ids = SequenceIds()
    val store = MemoryReadingStore(ids)
    assert(store.insertHub(sampleHub, None).isRight)
    val ticker = Ticker.manualTicker
    val step = new AtomicInteger(0)
    val limiter = RateLimiter.newBuilder
      .withPermitsPerSecond(1.0)
      .withBurstSize(1)
      .withTicker(ticker)
      .build()
    val gate = HubFetchGate(
      HubFetchGate.newGates(),
      _ => HubGate(CircuitBreaker.withFailureThreshold(1, 1), limiter),
      RetriableHubError.policy(0, 0, 1),
      _ =>
        step.incrementAndGet() match
          case 1 => ReadBody.Text(ApiFixture.LivingRoom)
          case 2 => ReadBody.Status(503)
          case 3 => ReadBody.Invalid
          case _ => throw new IOException("down"),
    )
    val service = new ScrapeService(gate, LatestExposition.open, PrometheusTextParser(), store, fixedClock, ids)

    service.scrape(sampleHub, None) match
      case ScrapeAttempt.Stored(rec) => assert(rec.outcome == ScrapeOutcome.Succeeded(1, 6))
      case other                     => fail(s"Expected Stored, got $other.")
    assert(service.lastExposition(Hub) == Some(ApiFixture.LivingRoom))

    assert(service.scrape(sampleHub, None) == ScrapeAttempt.Shed)
    assert(service.lastExposition(Hub) == Some(ApiFixture.LivingRoom))

    val _ = ticker.advance(1, TimeUnit.SECONDS)
    service.scrape(sampleHub, None) match
      case ScrapeAttempt.Stored(rec) => assert(rec.outcome == ScrapeOutcome.upstreamStatus(503))
      case other                     => fail(s"Expected Stored(503), got $other.")
    assert(service.lastExposition(Hub) == Some(ApiFixture.LivingRoom))

    val _ = ticker.advance(1, TimeUnit.SECONDS)
    service.scrape(sampleHub, None) match
      case ScrapeAttempt.Stored(rec) => assert(rec.outcome == ScrapeOutcome.expositionInvalid)
      case other                     => fail(s"Expected Stored(expositionInvalid), got $other.")
    assert(service.lastExposition(Hub) == Some(ApiFixture.LivingRoom))

    val _ = ticker.advance(1, TimeUnit.SECONDS)
    service.scrape(sampleHub, None) match
      case ScrapeAttempt.Stored(rec) => assert(rec.outcome == ScrapeOutcome.upstreamUnavailable)
      case other                     => fail(s"Expected Stored(upstreamUnavailable), got $other.")
    assert(service.lastExposition(Hub) == Some(ApiFixture.LivingRoom))

    val _ = ticker.advance(1, TimeUnit.SECONDS)
    assert(service.scrape(sampleHub, None) == ScrapeAttempt.Open)
    assert(service.lastExposition(Hub) == Some(ApiFixture.LivingRoom))
  }

  test("ScrapeService records UPSTREAM_UNAVAILABLE for out-of-range and exception-200 upstream statuses") {
    val retryCtx = RetriableHubError.policy(0, 0, 1)
    val invalidErrors: Seq[Throwable] = Seq(
      HttpException("ok", HttpStatus.Ok_200),
      HttpException("zero", HttpStatus.ofCode(0)),
      HttpException("low", HttpStatus.ofCode(99)),
      HttpException("high", HttpStatus.ofCode(600)),
      HttpMaxRetryException(Response(HttpStatus.Ok_200), retryCtx, new Exception("ok")),
      HttpMaxRetryException(Response(HttpStatus.ofCode(0)), retryCtx, new Exception("zero")),
      HttpMaxRetryException(Response(HttpStatus.ofCode(99)), retryCtx, new Exception("low")),
      HttpMaxRetryException(Response(HttpStatus.ofCode(600)), retryCtx, new Exception("high")),
    )
    invalidErrors.foreach { error =>
      val ids = SequenceIds()
      val store = MemoryReadingStore(ids)
      assert(store.insertHub(sampleHub, None).isRight)
      val gate = gated(0, RateLimiter.unlimited, CircuitBreaker.withFailureThreshold(5, 10), _ => throw error)
      val service = new ScrapeService(gate, LatestExposition.open, PrometheusTextParser(), store, fixedClock, ids)
      service.scrape(sampleHub, None) match
        case ScrapeAttempt.Stored(rec) => assert(rec.outcome == ScrapeOutcome.upstreamUnavailable)
        case other                     => fail(s"Expected Stored(upstreamUnavailable), got $other.")
    }

    Seq(0, 99, 200, 600).foreach { invalidCode =>
      val ids = SequenceIds()
      val store = MemoryReadingStore(ids)
      assert(store.insertHub(sampleHub, None).isRight)
      val gate = gated(0, RateLimiter.unlimited, CircuitBreaker.withFailureThreshold(5, 10), _ => ReadBody.Status(invalidCode))
      val service = new ScrapeService(gate, LatestExposition.open, PrometheusTextParser(), store, fixedClock, ids)
      service.scrape(sampleHub, None) match
        case ScrapeAttempt.Stored(rec) => assert(rec.outcome == ScrapeOutcome.upstreamUnavailable)
        case other                     => fail(s"Expected Stored(upstreamUnavailable) for code $invalidCode, got $other.")
    }
  }

  test("ScrapeService clamps finished instant to started when clock steps backwards") {
    val instants = Vector(Instant.ofEpochMilli(2000L), Instant.ofEpochMilli(1500L))
    val reads = new AtomicInteger(0)
    val backwardClock = new Clock:
      override def getZone: ZoneId = ZoneOffset.UTC
      override def withZone(zone: ZoneId): Clock = this
      override def instant(): Instant = instants(reads.getAndIncrement())

    val ids = SequenceIds()
    val store = MemoryReadingStore(ids)
    assert(store.insertHub(sampleHub, None).isRight)
    val gate = gated(
      0,
      RateLimiter.unlimited,
      CircuitBreaker.withFailureThreshold(5, 10),
      _ => ReadBody.Text(ApiFixture.LivingRoom),
    )
    val service = new ScrapeService(gate, LatestExposition.open, PrometheusTextParser(), store, backwardClock, ids)

    service.scrape(sampleHub, None) match
      case ScrapeAttempt.Stored(record) =>
        assert(reads.get() == 2)
        assert(record.startedAt == Instant.ofEpochMilli(2000L))
        assert(record.finishedAt == Instant.ofEpochMilli(2000L))
        val sensors = store.listSensors(Hub, None, 10)
        assert(sensors.size == 1)
        val samples = store.latestSamples(Hub, sensors.head.sensorId)
        assert(samples.nonEmpty)
        assert(samples.forall(_.observedAt == Instant.ofEpochMilli(2000L)))
      case other => fail(s"Expected Stored, got $other.")
  }

  test("ScrapeService accepts a narrow ScrapeStore without implementing ReadingStore") {
    val ids = SequenceIds()
    val recorded = scala.collection.mutable.ArrayBuffer.empty[ScrapeCommit]
    val narrowStore = new ScrapeStore:
      def commitScrape(commit: ScrapeCommit, record: Option[ScrapeRecord => IdempotencyWrite]): ScrapeRecord =
        recorded += commit
        ScrapePlan.of(commit, Vector.empty, ids).record

      def commitScrapeIfPresent(
          commit: ScrapeCommit,
          record: Option[ScrapeRecord => IdempotencyWrite],
      ): Option[ScrapeRecord] =
        Some(commitScrape(commit, record))

    val gate = gated(
      0,
      RateLimiter.unlimited,
      CircuitBreaker.withFailureThreshold(5, 10),
      _ => ReadBody.Text(ApiFixture.LivingRoom),
    )
    val service = new ScrapeService(gate, LatestExposition.open, PrometheusTextParser(), narrowStore, fixedClock, ids)

    service.scrape(sampleHub, None) match
      case ScrapeAttempt.Stored(record) =>
        assert(record.outcome == ScrapeOutcome.Succeeded(1, 6))
      case other => fail(s"Expected Stored, got $other.")
    assert(recorded.length == 1)
    assert(service.lastExposition(Hub) == Some(ApiFixture.LivingRoom))
  }

  private def gated(
      maxRetry: Int,
      limiter: RateLimiter,
      breaker: CircuitBreaker,
      read: String => ReadBody,
  ): HubFetchGate =
    val gate = HubGate(breaker, limiter)
    HubFetchGate(HubFetchGate.newGates(), _ => gate, RetriableHubError.policy(maxRetry, 0, 1), read)

  /** Production breaker, limiter rate, and retry count, wired to a manual ticker and zero-delay retry so tests never flake or sleep. */
  private def deterministicService(
      fetcher: MetricsFetcher,
      store: MemoryReadingStore,
      ids: SequenceIds,
      ticker: Ticker,
  ): ScrapeService =
    val retry = RetriableHubError.policy(HubFetchGate.RetryLimit, 0, 1)
    val openGate = (hubId: String) =>
      val limiter = RateLimiter.newBuilder
        .withPermitsPerSecond(HubFetchGate.PermitsPerSecond)
        .withBurstSize(HubFetchGate.BurstSize)
        .withTicker(ticker)
        .build()
      HubGate(HubFetchGate.breakerFor(hubId), limiter)
    val gate = HubFetchGate(HubFetchGate.newGates(), openGate, retry, fetcher.fetch)
    new ScrapeService(gate, LatestExposition.open, PrometheusTextParser(), store, fixedClock, ids)

  private def sampleHub: HubRecord =
    HubRecord(Hub, HubUrl, Instant.EPOCH, Instant.EPOCH)

  private def fixedClock: Clock =
    Clock.fixed(Instant.EPOCH, ZoneOffset.UTC)
