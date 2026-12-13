package com.worxbend.chillmate.platform.scrape

import com.worxbend.chillmate.platform.ApiFixture
import com.worxbend.chillmate.platform.domain.HubId
import com.worxbend.chillmate.platform.domain.HubRecord
import com.worxbend.chillmate.platform.domain.ScrapeFailure
import com.worxbend.chillmate.platform.domain.ScrapeOutcome
import com.worxbend.chillmate.platform.domain.SequenceIds
import com.worxbend.chillmate.platform.parse.PrometheusTextParser
import com.worxbend.chillmate.platform.store.MemoryReadingStore

import wvlet.uni.control.CircuitBreaker
import wvlet.uni.control.FiberCancelledException
import wvlet.uni.control.RateLimiter
import wvlet.uni.control.ResultClass
import wvlet.uni.control.Retry
import wvlet.uni.control.cache.Cache
import wvlet.uni.http.HttpClientConfig
import wvlet.uni.http.HttpContent
import wvlet.uni.http.HttpException
import wvlet.uni.http.HttpExceptionClassifier
import wvlet.uni.http.HttpMaxRetryException
import wvlet.uni.http.HttpStatus
import wvlet.uni.http.HttpSyncClient
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.rx.Ticker
import wvlet.uni.test.UniTest
import wvlet.uni.util.Result

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.LockSupport

class HubControlsTest extends UniTest:
  private val HubUrl = "http://hub/metrics"
  private val Hub = HubId.trusted("living-room")
  private val WaitTimeoutNanos = 3000000000L

  test("an open breaker does not call the hub again") {
    val calls = new AtomicInteger(0)
    val gate = gated(2, RateLimiter.unlimited, CircuitBreaker.withFailureThreshold(1, 1), _ =>
      calls.incrementAndGet()
      throw new IOException("down")
    )
    assert(gate.fetch("hub", HubUrl) == HubFetch.Unavailable)
    assert(calls.get() == 2)
    assert(gate.fetch("hub", HubUrl) == HubFetch.Open)
    assert(calls.get() == 2)
  }

  test("transport failure retries then returns the body") {
    val calls = new AtomicInteger(0)
    val gate = gated(2, RateLimiter.unlimited, CircuitBreaker.withFailureThreshold(5, 10), _ =>
      calls.incrementAndGet() match
        case 1 => throw new IOException("down")
        case _ => ReadBody.Text("ok")
    )
    assert(gate.fetch("hub", HubUrl) == HubFetch.Text("ok"))
    assert(calls.get() == 2)
  }

  test("HubFetchGate isolates circuit breakers and rate limiters per hub") {
    val breakerCalls = new AtomicInteger(0)
    val breakerGate = HubFetchGate(
      HubFetchGate.newGates(),
      hubId => HubGate(CircuitBreaker.withFailureThreshold(1, 1).withName(hubId), RateLimiter.unlimited),
      RetriableHubError.policy(0, 0, 1),
      url =>
        breakerCalls.incrementAndGet()
        if url.endsWith("/hub-a") then throw new IOException("hub-a down")
        else ReadBody.Text("ok-b")
      ,
    )
    assert(breakerGate.fetch("hub-a", s"$HubUrl/hub-a") == HubFetch.Unavailable)
    assert(breakerGate.fetch("hub-a", s"$HubUrl/hub-a") == HubFetch.Open)
    assert(breakerGate.fetch("hub-b", s"$HubUrl/hub-b") == HubFetch.Text("ok-b"))
    assert(breakerCalls.get() == 2)

    val ticker = Ticker.manualTicker
    val limiterCalls = new AtomicInteger(0)
    val limiterGate = HubFetchGate(
      HubFetchGate.newGates(),
      hubId =>
        val limiter = RateLimiter.newBuilder
          .withPermitsPerSecond(1.0)
          .withBurstSize(1)
          .withTicker(ticker)
          .build()
        HubGate(CircuitBreaker.withFailureThreshold(5, 10).withName(hubId), limiter),
      RetriableHubError.policy(0, 0, 1),
      url =>
        limiterCalls.incrementAndGet()
        ReadBody.Text(url),
    )
    assert(limiterGate.fetch("hub-a", s"$HubUrl/hub-a") == HubFetch.Text(s"$HubUrl/hub-a"))
    assert(limiterGate.fetch("hub-a", s"$HubUrl/hub-a") == HubFetch.Shed)
    assert(limiterGate.fetch("hub-b", s"$HubUrl/hub-b") == HubFetch.Text(s"$HubUrl/hub-b"))
    assert(limiterCalls.get() == 2)
  }

  test("a permanent status is not retried and does not open the breaker") {
    val calls = new AtomicInteger(0)
    val gate = gated(2, RateLimiter.unlimited, CircuitBreaker.withFailureThreshold(1, 1), _ =>
      calls.incrementAndGet()
      ReadBody.Status(404)
    )
    assert(gate.fetch("hub", HubUrl) == HubFetch.Status(404))
    assert(gate.fetch("hub", HubUrl) == HubFetch.Status(404))
    assert(calls.get() == 2)
  }

  test("a shed does not call the hub or open the breaker") {
    val calls = new AtomicInteger(0)
    val ticker = Ticker.manualTicker
    val limiter = RateLimiter.newBuilder
      .withPermitsPerSecond(1.0)
      .withBurstSize(1)
      .withTicker(ticker)
      .build()
    val gate = gated(2, limiter, CircuitBreaker.withFailureThreshold(1, 1), _ =>
      calls.incrementAndGet()
      ReadBody.Text("ok")
    )
    assert(gate.fetch("hub", HubUrl) == HubFetch.Text("ok"))
    assert(gate.fetch("hub", HubUrl) == HubFetch.Shed)
    val _ = ticker.advance(1, TimeUnit.SECONDS)
    assert(gate.fetch("hub", HubUrl) == HubFetch.Text("ok"))
    assert(calls.get() == 2)
  }

  test("HubFetchGate isolates circuit breakers and rate limiters per hub") {
    val breakerCalls = new AtomicInteger(0)
    val breakerGate = HubFetchGate(
      HubFetchGate.newGates(),
      hubId => HubGate(CircuitBreaker.withFailureThreshold(1, 1).withName(hubId), RateLimiter.unlimited),
      RetriableHubError.policy(0, 0, 1),
      url =>
        breakerCalls.incrementAndGet()
        if url.endsWith("/hub-a") then throw new IOException("hub-a down")
        else ReadBody.Text("ok-b")
      ,
    )
    assert(breakerGate.fetch("hub-a", s"$HubUrl/hub-a") == HubFetch.Unavailable)
    assert(breakerGate.fetch("hub-a", s"$HubUrl/hub-a") == HubFetch.Open)
    assert(breakerGate.fetch("hub-b", s"$HubUrl/hub-b") == HubFetch.Text("ok-b"))
    assert(breakerCalls.get() == 2)

    val ticker = Ticker.manualTicker
    val limiterCalls = new AtomicInteger(0)
    val limiterGate = HubFetchGate(
      HubFetchGate.newGates(),
      hubId =>
        val limiter = RateLimiter.newBuilder
          .withPermitsPerSecond(1.0)
          .withBurstSize(1)
          .withTicker(ticker)
          .build()
        HubGate(CircuitBreaker.withFailureThreshold(5, 10).withName(hubId), limiter),
      RetriableHubError.policy(0, 0, 1),
      url =>
        limiterCalls.incrementAndGet()
        ReadBody.Text(url),
    )
    assert(limiterGate.fetch("hub-a", s"$HubUrl/hub-a") == HubFetch.Text(s"$HubUrl/hub-a"))
    assert(limiterGate.fetch("hub-a", s"$HubUrl/hub-a") == HubFetch.Shed)
    assert(limiterGate.fetch("hub-b", s"$HubUrl/hub-b") == HubFetch.Text(s"$HubUrl/hub-b"))
    assert(limiterCalls.get() == 2)
  }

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

  test("a failed stream read still closes the stream") {
    val closed = new AtomicBoolean(false)
    val input = new InputStream:
      override def read(): Int = throw new IOException("boom")
      override def close(): Unit = closed.set(true)
    val content = HttpContent.stream(input, 1L, None)
    val thrown =
      try
        val _ = MetricsRead.fromContent(Some("text/plain"), content)
        false
      catch case _: IOException => true
    assert(thrown)
    assert(closed.get())
  }

  test("an oversized body is rejected and the stream is closed") {
    val closed = new AtomicBoolean(false)
    val remaining = new AtomicInteger(MetricsRead.MaxBodyBytes + 1)
    val input = new SizedStream(remaining, closed)
    val content = HttpContent.stream(input, remaining.get().toLong, None)
    assert(MetricsRead.fromContent(Some("text/plain"), content) == ReadBody.Invalid)
    assert(closed.get())
  }

  test("text/plain is accepted and other bodies are rejected") {
    val plain = "text/plain; charset=utf-8"
    val text = MetricsRead.fromContent(Some(plain), HttpContent.bytes("ok".getBytes(StandardCharsets.UTF_8)))
    assert(text == ReadBody.Text("ok"))
    val binary = MetricsRead.fromContent(Some("application/octet-stream"), HttpContent.bytes(Array.emptyByteArray))
    assert(binary == ReadBody.Invalid)
    val broken = MetricsRead.fromContent(Some("text/plain"), HttpContent.bytes(Array[Byte](-1)))
    assert(broken == ReadBody.Invalid)
  }

  test("cancel stops the loop after the current pass") {
    val calls = new AtomicInteger(0)
    val loop = new HubScrapeLoop(60000L, 50L, 2, _ =>
      calls.incrementAndGet()
      ()
    )
    val task = loop.start(() => Seq(HubTarget("hub", HubUrl)))
    try
      waitUntil(task.progress.contains(1))
      task.cancel()
      waitUntil(task.isDone)
      assert(task.isCancelled)
      assert(task.await() == Result.Success(()))
      assert(calls.get() == 1)
    finally
      task.cancel()
      waitUntil(task.isDone)
  }

  test("one pass runs every hub and at most two at once") {
    val firstWaveEntered = new CountDownLatch(2)
    val releaseFirstWave = new CountDownLatch(1)
    val inFlight = new AtomicInteger(0)
    val maxSeen = new AtomicInteger(0)
    val finished = new AtomicInteger(0)
    val loop = new HubScrapeLoop(60000L, 50L, 2, _ =>
      val now = inFlight.incrementAndGet()
      maxSeen.updateAndGet(seen => math.max(seen, now))
      firstWaveEntered.countDown()
      assert(releaseFirstWave.await(3, TimeUnit.SECONDS))
      inFlight.decrementAndGet()
      finished.incrementAndGet()
      ()
    )
    val hubs = (1 to 4).map(n => HubTarget(s"hub-$n", s"$HubUrl/$n")).toList
    val task = loop.start(() => hubs)
    try
      assert(firstWaveEntered.await(3, TimeUnit.SECONDS))
      assert(inFlight.get() == 2)
      assert(maxSeen.get() == 2)
      releaseFirstWave.countDown()
      waitUntil(task.progress.contains(4))
    finally
      releaseFirstWave.countDown()
      task.cancel()
      waitUntil(task.isDone)
    assert(task.await() == Result.Success(()))
    assert(finished.get() == 4)
    assert(maxSeen.get() == 2)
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
      case other                    => throw AssertionError(s"Expected Stored, got $other.")
    assert(service.scrape(sampleHub, None) == ScrapeAttempt.Shed)
    assert(calls.get() == 1)
    assert(store.listScrapes(Hub, None, 10).length == 1)
    assert(service.lastExposition(Hub) == Some("nope\n"))

    val _ = ticker.advance(1, TimeUnit.SECONDS)
    service.scrape(sampleHub, None) match
      case ScrapeAttempt.Stored(_) => ()
      case other                    => throw AssertionError(s"Expected Stored after permit refill, got $other.")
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
      case other => throw AssertionError(s"Expected Stored, got $other.")
    assert(calls.get() == 2)
    assert(service.lastExposition(Hub).isEmpty)
    assert(store.listScrapes(Hub, None, 10).length == 1)
  }

  test("http retry keeps 410 permanent and follows the classifier for eof") {
    val gone = HttpException("gone", HttpStatus.ofCode(410))
    assert(!RetriableHubError.isRetriable(gone))
    val eof = new EOFException("closed")
    val verdict = HttpExceptionClassifier.classifyExecutionFailure(eof).isRetryable
    assert(verdict)
    assert(RetriableHubError.isRetriable(eof))
  }

  test("classify ignores fatal throwables and InterruptedException") {
    assert(!RetriableHubError.classify.isDefinedAt(new InterruptedException("stop")))
    assert(!RetriableHubError.classify.isDefinedAt(new OutOfMemoryError("oom")))
    assert(RetriableHubError.classify(new IOException("reset")).isRetryable)
    assert(!RetriableHubError.classify(HttpException("gone", HttpStatus.ofCode(410))).isRetryable)
  }

  test("non-retriable HTTP and transport errors stay HubFetch values") {
    val statusCalls = new AtomicInteger(0)
    val statusGate = gated(2, RateLimiter.unlimited, CircuitBreaker.withFailureThreshold(5, 10), _ =>
      statusCalls.incrementAndGet()
      throw HttpException("gone", HttpStatus.ofCode(410))
    )
    assert(statusGate.fetch("hub", HubUrl) == HubFetch.Status(410))
    assert(statusCalls.get() == 1)

    val maxRetryGate = gated(2, RateLimiter.unlimited, CircuitBreaker.withFailureThreshold(5, 10), _ =>
      throw HttpMaxRetryException(Response(HttpStatus.Gone_410), RetriableHubError.policy(0, 0, 1), new Exception("gone"))
    )
    assert(maxRetryGate.fetch("hub", HubUrl) == HubFetch.Status(410))

    val noStatusGate = gated(2, RateLimiter.unlimited, CircuitBreaker.withFailureThreshold(5, 10), _ =>
      throw HttpException("unclassified")
    )
    assert(noStatusGate.fetch("hub", HubUrl) == HubFetch.Unavailable)

    val nonRetrying = Retry.withJitter(maxRetry = 2, initialIntervalMillis = 0, maxIntervalMillis = 1).retryOn {
      case error => ResultClass.nonRetryableFailure(error)
    }
    val ioGate = HubFetchGate(
      HubFetchGate.newGates(),
      _ => HubGate(CircuitBreaker.withFailureThreshold(5, 10), RateLimiter.unlimited),
      nonRetrying,
      _ => throw new IOException("broken"),
    )
    assert(ioGate.fetch("hub", HubUrl) == HubFetch.Unavailable)

    val timeoutGate = HubFetchGate(
      HubFetchGate.newGates(),
      _ => HubGate(CircuitBreaker.withFailureThreshold(5, 10), RateLimiter.unlimited),
      nonRetrying,
      _ => throw new TimeoutException("timed out"),
    )
    assert(timeoutGate.fetch("hub", HubUrl) == HubFetch.Unavailable)
  }

  test("HubScrapeLoop rejects invalid configuration") {
    def rejected(build: => HubScrapeLoop): Boolean =
      try
        val _ = build
        false
      catch case _: IllegalArgumentException => true

    assert(rejected(new HubScrapeLoop(-1L, 50L, 1, _ => ())))
    assert(rejected(new HubScrapeLoop(0L, 0L, 1, _ => ())))
    assert(rejected(new HubScrapeLoop(0L, -10L, 1, _ => ())))
    assert(rejected(new HubScrapeLoop(0L, 50L, 0, _ => ())))
    assert(!rejected(new HubScrapeLoop(0L, 50L, 1, _ => ())))
  }

  test("HubScrapeLoop isolates hub and listing failures so the periodic loop keeps running") {
    val listCalls = new AtomicInteger(0)
    val succeeded = new AtomicInteger(0)
    val loop = new HubScrapeLoop(20L, 10L, 2, target =>
      if target.hubId == "bad" then throw new RuntimeException("hub failed")
      else
        succeeded.incrementAndGet()
        ()
    )
    val targets = Seq(HubTarget("bad", s"$HubUrl/bad"), HubTarget("good", s"$HubUrl/good"))
    val task = loop.start { () =>
      if listCalls.incrementAndGet() == 1 then throw new RuntimeException("db glitch")
      else targets
    }
    try
      waitUntil(succeeded.get() >= 2)
    finally
      task.cancel()
      waitUntil(task.isDone)
    assert(task.await() == Result.Success(()))
    assert(listCalls.get() >= 3)
  }

  test("HubScrapeLoop exits cleanly when cancelled during an in-flight pass") {
    val entered = new CountDownLatch(1)
    val hold = new CountDownLatch(1)
    val loop = new HubScrapeLoop(60000L, 50L, 2, _ =>
      entered.countDown()
      val _ = hold.await(5, TimeUnit.SECONDS)
    )
    val task = loop.start(() => Seq(HubTarget("slow-1", s"$HubUrl/1"), HubTarget("slow-2", s"$HubUrl/2")))
    try
      assert(entered.await(3, TimeUnit.SECONDS))
      task.cancel()
      waitUntil(task.isDone)
      assert(task.isCancelled)
      assert(task.await() == Result.Success(()))
    finally
      hold.countDown()
      task.cancel()
      waitUntil(task.isDone)
  }

  test("HubScrapeLoop stops cleanly when listing or scraping throws cancellation exceptions") {
    val listCalls = new AtomicInteger(0)
    val listCancelLoop = new HubScrapeLoop(10L, 10L, 1, _ => ())
    val listCancelTask = listCancelLoop.start { () =>
      listCalls.incrementAndGet()
      throw new FiberCancelledException()
    }
    try
      waitUntil(listCancelTask.isDone)
      assert(listCalls.get() == 1)
      assert(listCancelTask.await() == Result.Success(()))
    finally
      listCancelTask.cancel()
      waitUntil(listCancelTask.isDone)

    val interruptCalls = new AtomicInteger(0)
    val interruptLoop = new HubScrapeLoop(10L, 10L, 1, _ => ())
    val interruptTask = interruptLoop.start { () =>
      interruptCalls.incrementAndGet()
      throw new InterruptedException("external stop")
    }
    try
      waitUntil(interruptTask.isDone)
      assert(interruptCalls.get() == 1)
      assert(interruptTask.await() == Result.Success(()))
    finally
      interruptTask.cancel()
      waitUntil(interruptTask.isDone)

    val scrapeCalls = new AtomicInteger(0)
    val scrapeCancelLoop = new HubScrapeLoop(10L, 10L, 2, _ =>
      scrapeCalls.incrementAndGet()
      throw new FiberCancelledException()
    )
    val scrapeCancelTask = scrapeCancelLoop.start(() => Seq(HubTarget("hub-1", s"$HubUrl/1")))
    try
      waitUntil(scrapeCancelTask.isDone)
      assert(scrapeCalls.get() == 1)
      assert(scrapeCancelTask.await() == Result.Success(()))
    finally
      scrapeCancelTask.cancel()
      waitUntil(scrapeCancelTask.isDone)

    val scrapeInterruptCalls = new AtomicInteger(0)
    val scrapeInterruptLoop = new HubScrapeLoop(10L, 10L, 2, _ =>
      scrapeInterruptCalls.incrementAndGet()
      throw new InterruptedException("scrape interrupted")
    )
    val scrapeInterruptTask = scrapeInterruptLoop.start(() => Seq(HubTarget("hub-1", s"$HubUrl/1")))
    try
      waitUntil(scrapeInterruptTask.isDone)
      assert(scrapeInterruptCalls.get() == 1)
      assert(scrapeInterruptTask.await() == Result.Success(()))
    finally
      scrapeInterruptTask.cancel()
      waitUntil(scrapeInterruptTask.isDone)
  }

  test("MetricsRead rejects non-exact text/plain tokens and closes rejected streams") {
    val okBytes = HttpContent.bytes("ok".getBytes(StandardCharsets.UTF_8))
    assert(MetricsRead.fromContent(Some("TEXT/PLAIN; version=0.0.4; charset=utf-8"), okBytes) == ReadBody.Text("ok"))
    assert(MetricsRead.fromContent(Some(" text/plain ; charset=utf-8 "), okBytes) == ReadBody.Text("ok"))
    assert(MetricsRead.fromContent(Some("text/plain-other"), okBytes) == ReadBody.Invalid)
    assert(MetricsRead.fromContent(Some("text/plain-other; charset=utf-8"), okBytes) == ReadBody.Invalid)
    assert(MetricsRead.fromContent(None, okBytes) == ReadBody.Invalid)

    val wrongTypeClosed = new AtomicBoolean(false)
    val wrongTypeStream = new InputStream:
      override def read(): Int = -1
      override def close(): Unit = wrongTypeClosed.set(true)
    assert(
      MetricsRead.fromContent(Some("text/plain-other"), HttpContent.stream(wrongTypeStream, 0L, None)) ==
        ReadBody.Invalid
    )
    assert(wrongTypeClosed.get())

    val non200Closed = new AtomicBoolean(false)
    val non200Stream = new InputStream:
      override def read(): Int = -1
      override def close(): Unit = non200Closed.set(true)
    val client = stubClient(Response(HttpStatus.ServiceUnavailable_503).withContent(HttpContent.stream(non200Stream, 0L, None)))
    assert(MetricsRead.read(client, HubUrl) == ReadBody.Status(503))
    assert(non200Closed.get())

    val dupHeaderClosed = new AtomicBoolean(false)
    val dupHeaderStream = new InputStream:
      override def read(): Int = -1
      override def close(): Unit = dupHeaderClosed.set(true)
    val dupResponse = Response.ok
      .addHeader("Content-Type", "text/plain")
      .addHeader("Content-Type", "text/plain; charset=utf-8")
      .withContent(HttpContent.stream(dupHeaderStream, 0L, None))
    assert(MetricsRead.read(stubClient(dupResponse), HubUrl) == ReadBody.Invalid)
    assert(dupHeaderClosed.get())
  }

  test("RetriableHubError classifies status codes, HTTP exceptions, max-retry exceptions, and timeouts") {
    Seq(408, 429, 500, 502, 503, 504).foreach(code => assert(RetriableHubError.isRetriableStatus(code)))
    Seq(200, 302, 400, 404, 410).foreach(code => assert(!RetriableHubError.isRetriableStatus(code)))

    assert(RetriableHubError.isRetriable(HttpException("timeout", HttpStatus.RequestTimeout_408)))
    assert(RetriableHubError.isRetriable(HttpException("rate", HttpStatus.TooManyRequests_429)))
    assert(RetriableHubError.isRetriable(HttpException("unavailable", HttpStatus.ServiceUnavailable_503)))
    assert(!RetriableHubError.isRetriable(HttpException("bad", HttpStatus.BadRequest_400)))
    assert(!RetriableHubError.isRetriable(HttpException("missing", HttpStatus.NotFound_404)))

    val retryCtx = RetriableHubError.policy(0, 0, 1)
    val retriableMax = HttpMaxRetryException(Response(HttpStatus.ServiceUnavailable_503), retryCtx, new Exception("down"))
    val permanentMax = HttpMaxRetryException(Response(HttpStatus.NotFound_404), retryCtx, new Exception("missing"))
    val causeMax = HttpMaxRetryException(Response(HttpStatus.BadRequest_400), retryCtx, new IOException("reset"))
    val nullRespNonRetriable = new HttpMaxRetryException(null, retryCtx, new RuntimeException("failed"))
    val nullRespIo = new HttpMaxRetryException(null, retryCtx, new IOException("reset"))
    assert(RetriableHubError.isRetriable(retriableMax))
    assert(!RetriableHubError.isRetriable(permanentMax))
    assert(RetriableHubError.isRetriable(causeMax))
    assert(!RetriableHubError.isRetriable(nullRespNonRetriable))
    assert(RetriableHubError.isRetriable(nullRespIo))

    val timeout = new TimeoutException("timed out")
    assert(RetriableHubError.isRetriable(timeout) == HttpExceptionClassifier.classifyExecutionFailure(timeout).isRetryable)
  }

  test("HubFetchGate handles ReadBody.Invalid without retrying or opening breaker and retries retriable HTTP statuses") {
    val invalidCalls = new AtomicInteger(0)
    val invalidGate = gated(2, RateLimiter.unlimited, CircuitBreaker.withFailureThreshold(1, 1), _ =>
      invalidCalls.incrementAndGet()
      ReadBody.Invalid
    )
    assert(invalidGate.fetch("hub", HubUrl) == HubFetch.Invalid)
    assert(invalidGate.fetch("hub", HubUrl) == HubFetch.Invalid)
    assert(invalidCalls.get() == 2)

    val transientCalls = new AtomicInteger(0)
    val transientGate = gated(2, RateLimiter.unlimited, CircuitBreaker.withFailureThreshold(1, 1), _ =>
      transientCalls.incrementAndGet()
      throw HttpException("unavailable", HttpStatus.ServiceUnavailable_503)
    )
    assert(transientGate.fetch("hub", HubUrl) == HubFetch.Status(503))
    assert(transientCalls.get() == 2)
    assert(transientGate.fetch("hub", HubUrl) == HubFetch.Open)
    assert(transientCalls.get() == 2)
  }

  test("MetricsRead converts non-retriable HTTP exceptions to Status, rethrows retriable errors, and enforces exact body cap") {
    val nonRetriableHttp = failingClient(HttpException("missing", HttpStatus.NotFound_404))
    assert(MetricsRead.read(nonRetriableHttp, HubUrl) == ReadBody.Status(404))

    val nonRetriableMax = failingClient(
      HttpMaxRetryException(Response(HttpStatus.Gone_410), RetriableHubError.policy(0, 0, 1), new Exception("gone"))
    )
    assert(MetricsRead.read(nonRetriableMax, HubUrl) == ReadBody.Status(410))

    val retriableHttp = failingClient(HttpException("busy", HttpStatus.ServiceUnavailable_503))
    val _ = intercept[HttpException](MetricsRead.read(retriableHttp, HubUrl))

    val statuslessHttp = failingClient(HttpException("no status"))
    val _ = intercept[HttpException](MetricsRead.read(statuslessHttp, HubUrl))

    val exactBytes = Array.fill[Byte](MetricsRead.MaxBodyBytes)('a'.toByte)
    assert(MetricsRead.fromContent(Some("text/plain"), HttpContent.bytes(exactBytes)) == ReadBody.Text("a" * MetricsRead.MaxBodyBytes))
    val overBytes = Array.fill[Byte](MetricsRead.MaxBodyBytes + 1)('a'.toByte)
    assert(MetricsRead.fromContent(Some("text/plain"), HttpContent.bytes(overBytes)) == ReadBody.Invalid)

    val closed = new AtomicBoolean(false)
    val exactStream = new SizedStream(new AtomicInteger(MetricsRead.MaxBodyBytes), closed)
    MetricsRead.fromContent(Some("text/plain"), HttpContent.stream(exactStream, MetricsRead.MaxBodyBytes.toLong, None)) match
      case ReadBody.Text(text) => assert(text.length == MetricsRead.MaxBodyBytes)
      case other               => fail(s"Expected ReadBody.Text at exact cap, got $other.")
    assert(closed.get())
  }

  test("MetricsRead closes error response streams and rethrows transport or invalid-status max-retry errors") {
    val retryCtx = RetriableHubError.policy(0, 0, 1)
    def trackedStream(): (AtomicBoolean, HttpContent) =
      val closed = new AtomicBoolean(false)
      val input = new InputStream:
        override def read(): Int = -1
        override def close(): Unit = closed.set(true)
      (closed, HttpContent.stream(input, 0L, None))

    val (retriableMaxClosed, retriableMaxContent) = trackedStream()
    val retriableMax = HttpMaxRetryException(
      Response(HttpStatus.ServiceUnavailable_503).withContent(retriableMaxContent),
      retryCtx,
      new Exception("busy"),
    )
    val _ = intercept[HttpMaxRetryException](MetricsRead.read(failingClient(retriableMax), HubUrl))
    assert(retriableMaxClosed.get())

    val (nonRetriableMaxClosed, nonRetriableMaxContent) = trackedStream()
    val nonRetriableMax = HttpMaxRetryException(
      Response(HttpStatus.Gone_410).withContent(nonRetriableMaxContent),
      retryCtx,
      new Exception("gone"),
    )
    assert(MetricsRead.read(failingClient(nonRetriableMax), HubUrl) == ReadBody.Status(410))
    assert(nonRetriableMaxClosed.get())

    val (retriableHttpClosed, retriableHttpContent) = trackedStream()
    val retriableHttp = HttpException.serverError(
      "busy",
      HttpStatus.ServiceUnavailable_503,
      Some(Response(HttpStatus.ServiceUnavailable_503).withContent(retriableHttpContent)),
    )
    val _ = intercept[HttpException](MetricsRead.read(failingClient(retriableHttp), HubUrl))
    assert(retriableHttpClosed.get())

    val (nonRetriableHttpClosed, nonRetriableHttpContent) = trackedStream()
    val nonRetriableHttp = HttpException.clientError(
      "missing",
      HttpStatus.NotFound_404,
      Some(Response(HttpStatus.NotFound_404).withContent(nonRetriableHttpContent)),
    )
    assert(MetricsRead.read(failingClient(nonRetriableHttp), HubUrl) == ReadBody.Status(404))
    assert(nonRetriableHttpClosed.get())

    val nullRespMax = new HttpMaxRetryException(null, retryCtx, new RuntimeException("no response"))
    val _ = intercept[HttpMaxRetryException](MetricsRead.read(failingClient(nullRespMax), HubUrl))

    val zeroStatusMax = HttpMaxRetryException(Response(HttpStatus.ofCode(0)), retryCtx, new RuntimeException("zero"))
    val _ = intercept[HttpMaxRetryException](MetricsRead.read(failingClient(zeroStatusMax), HubUrl))

    val zeroStatusHttp = HttpException("zero", HttpStatus.ofCode(0))
    val _ = intercept[HttpException](MetricsRead.read(failingClient(zeroStatusHttp), HubUrl))

    val timeoutMax = HttpMaxRetryException(Response(HttpStatus.BadRequest_400), retryCtx, new TimeoutException("slow"))
    val _ = intercept[HttpMaxRetryException](MetricsRead.read(failingClient(timeoutMax), HubUrl))

    val statuslessCauseMax = HttpMaxRetryException(Response(HttpStatus.NotFound_404), retryCtx, HttpException("no status"))
    val _ = intercept[HttpException](MetricsRead.read(failingClient(statuslessCauseMax), HubUrl))

    val (nestedInnerClosed, nestedInnerContent) = trackedStream()
    val nestedStatusMax = HttpMaxRetryException(
      Response(HttpStatus.BadRequest_400),
      retryCtx,
      HttpMaxRetryException(
        Response(HttpStatus.Gone_410).withContent(nestedInnerContent),
        retryCtx,
        new Exception("gone"),
      ),
    )
    assert(MetricsRead.read(failingClient(nestedStatusMax), HubUrl) == ReadBody.Status(410))
    assert(nestedInnerClosed.get())

    val interruptedMax = HttpMaxRetryException(Response(HttpStatus.BadRequest_400), retryCtx, new InterruptedException("stop"))
    try
      val _ = intercept[InterruptedException](MetricsRead.read(failingClient(interruptedMax), HubUrl))
      assert(Thread.currentThread().isInterrupted)
    finally
      val _ = Thread.interrupted()
  }

  test("HubFetchGate classifies HttpMaxRetryException causes before falling back to positive status codes") {
    val retryCtx = RetriableHubError.policy(0, 0, 1)
    val nonRetrying = Retry.withJitter(maxRetry = 2, initialIntervalMillis = 0, maxIntervalMillis = 1).retryOn {
      case error => ResultClass.nonRetryableFailure(error)
    }
    def directGate(error: Throwable): HubFetchGate =
      HubFetchGate(
        HubFetchGate.newGates(),
        _ => HubGate(CircuitBreaker.withFailureThreshold(5, 10), RateLimiter.unlimited),
        nonRetrying,
        _ => throw error,
      )
    def retryingGate(error: Throwable): HubFetchGate =
      gated(1, RateLimiter.unlimited, CircuitBreaker.withFailureThreshold(5, 10), _ => throw error)

    val syntheticIo = HttpMaxRetryException(Response(HttpStatus.InternalServerError_500), retryCtx, new IOException("ConnectException"))
    assert(directGate(syntheticIo).fetch("hub", HubUrl) == HubFetch.Unavailable)
    assert(retryingGate(syntheticIo).fetch("hub", HubUrl) == HubFetch.Unavailable)

    val syntheticTimeout = HttpMaxRetryException(Response(HttpStatus.InternalServerError_500), retryCtx, new TimeoutException("timed out"))
    assert(directGate(syntheticTimeout).fetch("hub", HubUrl) == HubFetch.Unavailable)
    assert(retryingGate(syntheticTimeout).fetch("hub", HubUrl) == HubFetch.Unavailable)

    val statuslessInner = HttpMaxRetryException(Response(HttpStatus.InternalServerError_500), retryCtx, HttpException("conn failed"))
    assert(directGate(statuslessInner).fetch("hub", HubUrl) == HubFetch.Unavailable)
    assert(retryingGate(statuslessInner).fetch("hub", HubUrl) == HubFetch.Unavailable)

    val statusInner = HttpMaxRetryException(
      Response(HttpStatus.InternalServerError_500),
      retryCtx,
      HttpException("unavailable", HttpStatus.ServiceUnavailable_503),
    )
    assert(directGate(statusInner).fetch("hub", HubUrl) == HubFetch.Status(503))
    assert(retryingGate(statusInner).fetch("hub", HubUrl) == HubFetch.Status(503))

    val nestedIo = HttpMaxRetryException(
      Response(HttpStatus.InternalServerError_500),
      retryCtx,
      HttpMaxRetryException(Response(HttpStatus.InternalServerError_500), retryCtx, new IOException("reset")),
    )
    assert(directGate(nestedIo).fetch("hub", HubUrl) == HubFetch.Unavailable)
    assert(retryingGate(nestedIo).fetch("hub", HubUrl) == HubFetch.Unavailable)

    val nestedStatus = HttpMaxRetryException(
      Response(HttpStatus.InternalServerError_500),
      retryCtx,
      HttpMaxRetryException(Response(HttpStatus.ServiceUnavailable_503), retryCtx, new Exception("busy")),
    )
    assert(directGate(nestedStatus).fetch("hub", HubUrl) == HubFetch.Status(503))
    assert(retryingGate(nestedStatus).fetch("hub", HubUrl) == HubFetch.Status(503))

    val nullResp = new HttpMaxRetryException(null, retryCtx, new RuntimeException("failed"))
    assert(directGate(nullResp).fetch("hub", HubUrl) == HubFetch.Unavailable)
    assert(retryingGate(nullResp).fetch("hub", HubUrl) == HubFetch.Unavailable)

    val zeroMax = HttpMaxRetryException(Response(HttpStatus.ofCode(0)), retryCtx, new RuntimeException("zero"))
    assert(directGate(zeroMax).fetch("hub", HubUrl) == HubFetch.Unavailable)
    assert(retryingGate(zeroMax).fetch("hub", HubUrl) == HubFetch.Unavailable)

    val zeroHttp = HttpException("zero", HttpStatus.ofCode(0))
    assert(directGate(zeroHttp).fetch("hub", HubUrl) == HubFetch.Unavailable)
    assert(retryingGate(zeroHttp).fetch("hub", HubUrl) == HubFetch.Unavailable)

    val genuine503 = HttpMaxRetryException(Response(HttpStatus.ServiceUnavailable_503), retryCtx, new Exception("down"))
    assert(directGate(genuine503).fetch("hub", HubUrl) == HubFetch.Status(503))
    assert(retryingGate(genuine503).fetch("hub", HubUrl) == HubFetch.Status(503))

    val interruptedMax = HttpMaxRetryException(Response(HttpStatus.InternalServerError_500), retryCtx, new InterruptedException("stop"))
    val forceRetrying = Retry.withJitter(maxRetry = 1, initialIntervalMillis = 0, maxIntervalMillis = 1).retryOn {
      case error => ResultClass.retryableFailure(error)
    }
    val forcedRetryGate = HubFetchGate(
      HubFetchGate.newGates(),
      _ => HubGate(CircuitBreaker.withFailureThreshold(5, 10), RateLimiter.unlimited),
      forceRetrying,
      _ => throw interruptedMax,
    )
    Seq(directGate(interruptedMax), retryingGate(interruptedMax), forcedRetryGate).foreach { gate =>
      try
        val _ = intercept[InterruptedException](gate.fetch("hub", HubUrl))
        assert(Thread.currentThread().isInterrupted)
      finally
        val _ = Thread.interrupted()
    }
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
    val gate = gated(0, RateLimiter.unlimited, CircuitBreaker.withFailureThreshold(5, 10), _ =>
      ReadBody.Text(ApiFixture.LivingRoom)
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
      case other => throw AssertionError(s"Expected Stored, got $other.")
  }

  test("ScrapeService returns MissingHub without caching exposition when hub is absent at commit") {
    val ids = SequenceIds()
    val store = MemoryReadingStore(ids)
    val gate = gated(0, RateLimiter.unlimited, CircuitBreaker.withFailureThreshold(5, 10), _ =>
      ReadBody.Text(ApiFixture.LivingRoom)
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
          case _ => throw new IOException("down")
      ,
    )
    val service = new ScrapeService(gate, LatestExposition.open, PrometheusTextParser(), store, fixedClock, ids)

    // First scrape succeeds and caches LivingRoom.
    service.scrape(sampleHub, None) match
      case ScrapeAttempt.Stored(rec) => assert(rec.outcome == ScrapeOutcome.Succeeded(1, 6))
      case other                     => fail(s"Expected Stored, got $other.")
    assert(service.lastExposition(Hub) == Some(ApiFixture.LivingRoom))

    // Shed scrape preserves prior exposition.
    assert(service.scrape(sampleHub, None) == ScrapeAttempt.Shed)
    assert(service.lastExposition(Hub) == Some(ApiFixture.LivingRoom))

    // Upstream 503 preserves prior exposition.
    val _ = ticker.advance(1, TimeUnit.SECONDS)
    service.scrape(sampleHub, None) match
      case ScrapeAttempt.Stored(rec) => assert(rec.outcome == ScrapeOutcome.upstreamStatus(503))
      case other                     => fail(s"Expected Stored(503), got $other.")
    assert(service.lastExposition(Hub) == Some(ApiFixture.LivingRoom))

    // Invalid body preserves prior exposition.
    val _ = ticker.advance(1, TimeUnit.SECONDS)
    service.scrape(sampleHub, None) match
      case ScrapeAttempt.Stored(rec) => assert(rec.outcome == ScrapeOutcome.expositionInvalid)
      case other                     => fail(s"Expected Stored(expositionInvalid), got $other.")
    assert(service.lastExposition(Hub) == Some(ApiFixture.LivingRoom))

    // Unreachable transport error preserves prior exposition and opens breaker.
    val _ = ticker.advance(1, TimeUnit.SECONDS)
    service.scrape(sampleHub, None) match
      case ScrapeAttempt.Stored(rec) => assert(rec.outcome == ScrapeOutcome.upstreamUnavailable)
      case other                     => fail(s"Expected Stored(upstreamUnavailable), got $other.")
    assert(service.lastExposition(Hub) == Some(ApiFixture.LivingRoom))

    // Open breaker preserves prior exposition.
    val _ = ticker.advance(1, TimeUnit.SECONDS)
    assert(service.scrape(sampleHub, None) == ScrapeAttempt.Open)
    assert(service.lastExposition(Hub) == Some(ApiFixture.LivingRoom))
  }

  private def stubClient(response: Response): HttpSyncClient =
    new HttpSyncClient:
      override def config: HttpClientConfig = HttpClientConfig()
      override def send(request: Request): Response = response
      override def noRetry: HttpSyncClient = this
      override def withMaxRetry(maxRetry: Int): HttpSyncClient = this
      override def withConfig(config: HttpClientConfig): HttpSyncClient = this

  private def failingClient(error: Throwable): HttpSyncClient =
    new HttpSyncClient:
      override def config: HttpClientConfig = HttpClientConfig()
      override def send(request: Request): Response = throw error
      override def noRetry: HttpSyncClient = this
      override def withMaxRetry(maxRetry: Int): HttpSyncClient = this
      override def withConfig(config: HttpClientConfig): HttpSyncClient = this

  private def gated(
      maxRetry: Int,
      limiter: RateLimiter,
      breaker: CircuitBreaker,
      read: String => ReadBody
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

  private def waitUntil(ready: => Boolean): Unit =
    val deadline = System.nanoTime() + WaitTimeoutNanos
    def spin(): Unit =
      if ready || System.nanoTime() >= deadline then ()
      else
        LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(5))
        spin()
    spin()
    assert(ready)

  private final class SizedStream(remaining: AtomicInteger, closed: AtomicBoolean) extends InputStream:
    override def read(): Int =
      read(new Array[Byte](1), 0, 1) match
        case -1 => -1
        case _  => 'a'.toInt

    override def read(buffer: Array[Byte], offset: Int, length: Int): Int =
      val left = remaining.get()
      if left <= 0 then -1
      else
        val take = math.min(left, length)
        remaining.addAndGet(-take)
        java.util.Arrays.fill(buffer, offset, offset + take, 'a'.toByte)
        take

    override def close(): Unit = closed.set(true)
