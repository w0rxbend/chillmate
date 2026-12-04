package chillmate.platform.scrape

import chillmate.platform.domain.ErrorCode
import chillmate.platform.domain.HubRecord
import chillmate.platform.domain.SequenceIds
import chillmate.platform.parse.PrometheusTextParser
import chillmate.platform.store.MemoryReadingStore

import wvlet.uni.control.CircuitBreaker
import wvlet.uni.control.Control
import wvlet.uni.control.RateLimiter
import wvlet.uni.control.cache.Cache
import wvlet.uni.http.HttpContent
import wvlet.uni.http.HttpException
import wvlet.uni.http.HttpExceptionClassifier
import wvlet.uni.http.HttpStatus
import wvlet.uni.rx.Ticker
import wvlet.uni.test.UniTest

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class HubControlsTest extends UniTest:
  private val HubUrl = "http://hub/metrics"

  test("an open breaker does not call the hub again") {
    val calls = new AtomicInteger(0)
    val gate = gated(2, RateLimiter.unlimited, CircuitBreaker.withFailureThreshold(1, 1), _ =>
      calls.incrementAndGet() match
        case _ => throw new IOException("down")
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

  test("a permanent status is not retried and does not open the breaker") {
    val calls = new AtomicInteger(0)
    val gate = gated(2, RateLimiter.unlimited, CircuitBreaker.withFailureThreshold(1, 1), _ =>
      calls.incrementAndGet() match
        case _ => ReadBody.Status(404)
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
      calls.incrementAndGet() match
        case _ => ReadBody.Text("ok")
    )
    assert(gate.fetch("hub", HubUrl) == HubFetch.Text("ok"))
    assert(gate.fetch("hub", HubUrl) == HubFetch.Shed)
    ticker.advance(1, TimeUnit.SECONDS)
    assert(gate.fetch("hub", HubUrl) == HubFetch.Text("ok"))
    assert(calls.get() == 2)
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
    ticker.advance(31, TimeUnit.SECONDS)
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
        MetricsRead.fromContent(Some("text/plain"), content)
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

  test("the metrics client has one deadline pair and does not follow or retry") {
    Control.withResource(MetricsRead.sync()) { client =>
      assert(client.config.connectTimeoutMillis == MetricsRead.ConnectTimeoutMillis)
      assert(client.config.readTimeoutMillis == MetricsRead.ReadTimeoutMillis)
      assert(!client.config.followRedirects)
      assert(client.config.retryContext.maxRetry == 0)
    }
  }

  test("cancel stops the loop after the current pass") {
    val calls = new AtomicInteger(0)
    val loop = new HubScrapeLoop(60000L, 50L, 2, _ =>
      calls.incrementAndGet() match
        case _ => ()
    )
    val task = loop.start(() => Seq(HubTarget("hub", HubUrl)))
    waitUntil(task.progress.contains(1))
    task.cancel()
    waitUntil(task.isDone)
    assert(task.isCancelled)
    assert(calls.get() == 1)
  }

  test("one pass runs every hub and at most two at once") {
    val inFlight = new AtomicInteger(0)
    val maxSeen = new AtomicInteger(0)
    val finished = new AtomicInteger(0)
    val loop = new HubScrapeLoop(60000L, 50L, 2, _ =>
      val now = inFlight.incrementAndGet()
      maxSeen.updateAndGet(seen => math.max(seen, now))
      Thread.sleep(200)
      inFlight.decrementAndGet()
      finished.incrementAndGet()
      ()
    )
    val hubs = (1 to 4).map(n => HubTarget(s"hub-$n", s"$HubUrl/$n")).toList
    val task = loop.start(() => hubs)
    waitUntil(task.progress.contains(4))
    task.cancel()
    waitUntil(task.isDone)
    assert(finished.get() == 4)
    assert(maxSeen.get() <= 2)
    assert(maxSeen.get() > 1)
  }

  test("a shed does not store another scrape") {
    val calls = new AtomicInteger(0)
    val ids = SequenceIds()
    val store = MemoryReadingStore(ids)
    val fetcher = new MetricsFetcher:
      def fetch(url: String): FetchAttempt =
        calls.incrementAndGet() match
          case _ => FetchAttempt.Loaded(200, "text/plain", "nope\n".getBytes(StandardCharsets.UTF_8))
    val service = new ScrapeService(fetcher, PrometheusTextParser(), store, fixedClock, ids)
    service.scrape(sampleHub, None) match
      case ScrapeAttempt.Stored(_) => ()
      case other                    => assert(false, other.toString)
    assert(service.scrape(sampleHub, None) == ScrapeAttempt.Shed)
    assert(calls.get() == 1)
    assert(store.listScrapes("living-room", None, 10).length == 1)
    assert(service.lastExposition("living-room") == Some("nope\n"))
  }

  test("an unreachable hub is stored once and is not cached") {
    val calls = new AtomicInteger(0)
    val ids = SequenceIds()
    val store = MemoryReadingStore(ids)
    val fetcher = new MetricsFetcher:
      def fetch(url: String): FetchAttempt =
        calls.incrementAndGet() match
          case _ => throw new IOException("down")
    val service = new ScrapeService(fetcher, PrometheusTextParser(), store, fixedClock, ids)
    service.scrape(sampleHub, None) match
      case ScrapeAttempt.Stored(record) =>
        assert(record.errorCode.contains(ErrorCode.UpstreamUnavailable))
      case other =>
        assert(false, other.toString)
    assert(calls.get() == 2)
    assert(service.lastExposition("living-room").isEmpty)
    assert(store.listScrapes("living-room", None, 10).length == 1)
  }

  test("http retry keeps 410 permanent and follows the classifier for eof") {
    val gone = HttpException("gone", HttpStatus.ofCode(410))
    assert(!RetriableHubError.transport(gone))
    val eof = new EOFException("closed")
    val verdict = HttpExceptionClassifier.classifyExecutionFailure(eof).isRetryable
    assert(verdict)
    assert(RetriableHubError.transport(eof))
  }

  private def gated(
      maxRetry: Int,
      limiter: RateLimiter,
      breaker: CircuitBreaker,
      read: String => ReadBody
  ): HubFetchGate =
    val gates = Cache.newBuilder.withMaximumSize(4L).build[String, HubGate]()
    gates.put("hub", HubGate(breaker, limiter))
    HubFetchGate(gates, RetriableHubError.policy(maxRetry, 0, 1), read)

  private def sampleHub: HubRecord =
    HubRecord("living-room", HubUrl, Instant.EPOCH, Instant.EPOCH)

  private def fixedClock: Clock =
    Clock.fixed(Instant.EPOCH, ZoneOffset.UTC)

  private def waitUntil(ready: => Boolean): Unit =
    val deadline = System.nanoTime() + 3000000000L
    def spin(): Unit =
      if ready || System.nanoTime() >= deadline then ()
      else
        Thread.sleep(20)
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
