package com.worxbend.chillmate.platform.scrape

import wvlet.uni.control.CircuitBreaker
import wvlet.uni.control.RateLimiter
import wvlet.uni.control.ResultClass
import wvlet.uni.control.Retry
import wvlet.uni.http.HttpClientConfig
import wvlet.uni.http.HttpException
import wvlet.uni.http.HttpExceptionClassifier
import wvlet.uni.http.HttpMaxRetryException
import wvlet.uni.http.HttpStatus
import wvlet.uni.http.HttpSyncClient
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.rx.Ticker
import wvlet.uni.test.UniTest

import java.io.EOFException
import java.io.IOException
import java.io.UncheckedIOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class HubFetchGateTest extends UniTest:
  private val HubUrl = "http://hub/metrics"

  test("an open breaker does not call the hub again") {
    val calls = new AtomicInteger(0)
    val gate = gated(
      2,
      RateLimiter.unlimited,
      CircuitBreaker.withFailureThreshold(1, 1),
      _ =>
        calls.incrementAndGet()
        throw new IOException("down"),
    )
    assert(gate.fetch("hub", HubUrl) == HubFetch.Unavailable)
    assert(calls.get() == 2)
    assert(gate.fetch("hub", HubUrl) == HubFetch.Open)
    assert(calls.get() == 2)
  }

  test("transport failure retries then returns the body") {
    val calls = new AtomicInteger(0)
    val gate = gated(
      2,
      RateLimiter.unlimited,
      CircuitBreaker.withFailureThreshold(5, 10),
      _ =>
        calls.incrementAndGet() match
          case 1 => throw new IOException("down")
          case _ => ReadBody.Text("ok"),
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
        else ReadBody.Text("ok-b"),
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
    val gate = gated(
      2,
      RateLimiter.unlimited,
      CircuitBreaker.withFailureThreshold(1, 1),
      _ =>
        calls.incrementAndGet()
        ReadBody.Status(404),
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
    val gate = gated(
      2,
      limiter,
      CircuitBreaker.withFailureThreshold(1, 1),
      _ =>
        calls.incrementAndGet()
        ReadBody.Text("ok"),
    )
    assert(gate.fetch("hub", HubUrl) == HubFetch.Text("ok"))
    assert(gate.fetch("hub", HubUrl) == HubFetch.Shed)
    val _ = ticker.advance(1, TimeUnit.SECONDS)
    assert(gate.fetch("hub", HubUrl) == HubFetch.Text("ok"))
    assert(calls.get() == 2)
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
    val statusGate = gated(
      2,
      RateLimiter.unlimited,
      CircuitBreaker.withFailureThreshold(5, 10),
      _ =>
        statusCalls.incrementAndGet()
        throw HttpException("gone", HttpStatus.ofCode(410)),
    )
    assert(statusGate.fetch("hub", HubUrl) == HubFetch.Status(410))
    assert(statusCalls.get() == 1)

    val maxRetryGate = gated(
      2,
      RateLimiter.unlimited,
      CircuitBreaker.withFailureThreshold(5, 10),
      _ => throw HttpMaxRetryException(Response(HttpStatus.Gone_410), RetriableHubError.policy(0, 0, 1), new Exception("gone")),
    )
    assert(maxRetryGate.fetch("hub", HubUrl) == HubFetch.Status(410))

    val noStatusGate = gated(
      2,
      RateLimiter.unlimited,
      CircuitBreaker.withFailureThreshold(5, 10),
      _ => throw HttpException("unclassified"),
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
    val invalidGate = gated(
      2,
      RateLimiter.unlimited,
      CircuitBreaker.withFailureThreshold(1, 1),
      _ =>
        invalidCalls.incrementAndGet()
        ReadBody.Invalid,
    )
    assert(invalidGate.fetch("hub", HubUrl) == HubFetch.Invalid)
    assert(invalidGate.fetch("hub", HubUrl) == HubFetch.Invalid)
    assert(invalidCalls.get() == 2)

    val transientCalls = new AtomicInteger(0)
    val transientGate = gated(
      2,
      RateLimiter.unlimited,
      CircuitBreaker.withFailureThreshold(1, 1),
      _ =>
        transientCalls.incrementAndGet()
        throw HttpException("unavailable", HttpStatus.ServiceUnavailable_503),
    )
    assert(transientGate.fetch("hub", HubUrl) == HubFetch.Status(503))
    assert(transientCalls.get() == 2)
    assert(transientGate.fetch("hub", HubUrl) == HubFetch.Open)
    assert(transientCalls.get() == 2)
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

  test("synthetic 500 on HttpMaxRetryException never overrides non-retriable 4xx, 410, or EOF causes") {
    val retryCtx = RetriableHubError.policy(0, 0, 1)
    val wrapped404 = HttpMaxRetryException(
      Response(HttpStatus.InternalServerError_500),
      retryCtx,
      HttpException("missing", HttpStatus.NotFound_404),
    )
    val wrapped410 = HttpMaxRetryException(
      Response(HttpStatus.InternalServerError_500),
      retryCtx,
      HttpException("gone", HttpStatus.Gone_410),
    )
    val wrappedEof = HttpMaxRetryException(
      Response(HttpStatus.InternalServerError_500),
      retryCtx,
      new EOFException("closed"),
    )

    assert(!RetriableHubError.isRetriable(wrapped404))
    assert(!RetriableHubError.isRetriable(wrapped410))
    assert(
      RetriableHubError.isRetriable(wrappedEof) ==
        HttpExceptionClassifier.classifyExecutionFailure(new EOFException("closed")).isRetryable
    )

    val calls404 = new AtomicInteger(0)
    val gate404 = gated(
      2,
      RateLimiter.unlimited,
      CircuitBreaker.withFailureThreshold(5, 10),
      _ =>
        calls404.incrementAndGet()
        throw wrapped404,
    )
    assert(gate404.fetch("hub", HubUrl) == HubFetch.Status(404))
    assert(calls404.get() == 1)

    val calls410 = new AtomicInteger(0)
    val gate410 = gated(
      2,
      RateLimiter.unlimited,
      CircuitBreaker.withFailureThreshold(5, 10),
      _ =>
        calls410.incrementAndGet()
        throw wrapped410,
    )
    assert(gate410.fetch("hub", HubUrl) == HubFetch.Status(410))
    assert(calls410.get() == 1)

    // Through MetricsRead.read + HubFetchGate, synthetic 500 wrapping 410 performs zero retries and records no breaker failure.
    val endToEndCalls = new AtomicInteger(0)
    val client = countingFailingClient(endToEndCalls, wrapped410)
    val endToEndGate = gated(
      2,
      RateLimiter.unlimited,
      CircuitBreaker.withFailureThreshold(1, 1),
      url => MetricsRead.read(client, url),
    )
    assert(endToEndGate.fetch("hub", HubUrl) == HubFetch.Status(410))
    assert(endToEndCalls.get() == 1)
    assert(endToEndGate.fetch("hub", HubUrl) == HubFetch.Status(410))
    assert(endToEndCalls.get() == 2)
  }

  test("out-of-range and exception-200 statuses are non-retriable and map to HubFetch.Unavailable") {
    val retryCtx = RetriableHubError.policy(0, 0, 1)
    assert(!RetriableHubError.isRetriableStatus(0))
    assert(!RetriableHubError.isRetriableStatus(99))
    assert(!RetriableHubError.isRetriableStatus(200))
    assert(!RetriableHubError.isRetriableStatus(600))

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
      assert(!RetriableHubError.isRetriable(error))
      val gate = gated(0, RateLimiter.unlimited, CircuitBreaker.withFailureThreshold(5, 10), _ => throw error)
      assert(gate.fetch("hub", HubUrl) == HubFetch.Unavailable)
    }

    Seq(0, 99, 200, 600).foreach { invalidCode =>
      val gate = gated(0, RateLimiter.unlimited, CircuitBreaker.withFailureThreshold(5, 10), _ => ReadBody.Status(invalidCode))
      assert(gate.fetch("hub", HubUrl) == HubFetch.Unavailable)
    }
  }

  test("InterruptedException in direct, HttpException, HttpMaxRetryException, and Retry.MaxRetryException causes is never retried and never trips breaker") {
    val retryCtx = RetriableHubError.policy(0, 0, 1)
    val maxRetryWithInterrupt = Retry.MaxRetryException(retryCtx.nextRetry(new InterruptedException("retry interrupted")))

    val cases: Seq[Throwable] = Seq(
      new InterruptedException("direct"),
      HttpException("http interrupted", new InterruptedException("wrapped in http")),
      HttpMaxRetryException(Response(HttpStatus.InternalServerError_500), retryCtx, new InterruptedException("wrapped in max retry")),
      HttpMaxRetryException(
        Response(HttpStatus.InternalServerError_500),
        retryCtx,
        HttpException("nested", new InterruptedException("nested http interrupt")),
      ),
      maxRetryWithInterrupt,
    )

    cases.foreach { error =>
      assert(!RetriableHubError.isRetriable(error))

      val calls = new AtomicInteger(0)
      val succeedNext = new AtomicBoolean(false)
      val forceRetrying = Retry.withJitter(maxRetry = 2, initialIntervalMillis = 0, maxIntervalMillis = 1).retryOn {
        case err => ResultClass.retryableFailure(err)
      }
      val gate = HubFetchGate(
        HubFetchGate.newGates(),
        _ => HubGate(CircuitBreaker.withFailureThreshold(1, 1), RateLimiter.unlimited),
        forceRetrying,
        _ =>
          calls.incrementAndGet()
          if succeedNext.get() then ReadBody.Text("ok")
          else throw error,
      )
      try
        val _ = intercept[InterruptedException](gate.fetch("hub", HubUrl))
        assert(Thread.currentThread().isInterrupted)
        assert(calls.get() == 1)
      finally
        val _ = Thread.interrupted()

      succeedNext.set(true)
      assert(gate.fetch("hub", HubUrl) == HubFetch.Text("ok"))
    }
  }

  test("HubFetchGate unwraps multi-hop causes under synthetic 500 and statusless HttpException chains") {
    val retryCtx = RetriableHubError.policy(0, 0, 1)

    val multiHopIo = HttpMaxRetryException(
      Response(HttpStatus.InternalServerError_500),
      retryCtx,
      new UncheckedIOException(new IOException("reset")),
    )
    assert(RetriableHubError.isRetriable(multiHopIo))
    val multiHopIoCalls = new AtomicInteger(0)
    val multiHopIoGate = gated(
      2,
      RateLimiter.unlimited,
      CircuitBreaker.withFailureThreshold(5, 10),
      _ =>
        val _ = multiHopIoCalls.incrementAndGet()
        throw multiHopIo,
    )
    assert(multiHopIoGate.fetch("hub", HubUrl) == HubFetch.Unavailable)
    assert(multiHopIoCalls.get() == 2)

    val multiHop410 = HttpMaxRetryException(
      Response(HttpStatus.InternalServerError_500),
      retryCtx,
      new RuntimeException("wrap", HttpException("gone", HttpStatus.Gone_410)),
    )
    assert(!RetriableHubError.isRetriable(multiHop410))
    val multiHop410Calls = new AtomicInteger(0)
    val multiHop410Gate = gated(
      2,
      RateLimiter.unlimited,
      CircuitBreaker.withFailureThreshold(1, 1),
      _ =>
        val _ = multiHop410Calls.incrementAndGet()
        throw multiHop410,
    )
    assert(multiHop410Gate.fetch("hub", HubUrl) == HubFetch.Status(410))
    assert(multiHop410Calls.get() == 1)

    val statuslessIo = HttpException("conn failed", new IOException("reset"))
    assert(RetriableHubError.isRetriable(statuslessIo))
    val statuslessIoCalls = new AtomicInteger(0)
    val statuslessIoGate = gated(
      2,
      RateLimiter.unlimited,
      CircuitBreaker.withFailureThreshold(5, 10),
      _ =>
        statuslessIoCalls.incrementAndGet() match
          case 1 => throw statuslessIo
          case _ => ReadBody.Text("recovered"),
    )
    assert(statuslessIoGate.fetch("hub", HubUrl) == HubFetch.Text("recovered"))
    assert(statuslessIoCalls.get() == 2)

    val statuslessRetryIo = HttpException("outer", Retry.MaxRetryException(retryCtx.nextRetry(new IOException("reset"))))
    assert(RetriableHubError.isRetriable(statuslessRetryIo))
    val statuslessRetryIoGate = gated(2, RateLimiter.unlimited, CircuitBreaker.withFailureThreshold(5, 10), _ => throw statuslessRetryIo)
    assert(statuslessRetryIoGate.fetch("hub", HubUrl) == HubFetch.Unavailable)

    val statuslessNested410 = HttpException("outer", HttpException("gone", HttpStatus.Gone_410))
    val statuslessMaxRetry410 = HttpException(
      "outer",
      HttpMaxRetryException(Response(HttpStatus.Gone_410), retryCtx, new Exception("gone")),
    )
    Seq(statuslessNested410, statuslessMaxRetry410).foreach { error =>
      assert(!RetriableHubError.isRetriable(error))
      val calls = new AtomicInteger(0)
      val gate = gated(
        2,
        RateLimiter.unlimited,
        CircuitBreaker.withFailureThreshold(1, 1),
        _ =>
          val _ = calls.incrementAndGet()
          throw error,
      )
      assert(gate.fetch("hub", HubUrl) == HubFetch.Status(410))
      assert(calls.get() == 1)
    }

    val multiHopInterruptCases: Seq[Throwable] = Seq(
      HttpMaxRetryException(
        Response(HttpStatus.InternalServerError_500),
        retryCtx,
        new RuntimeException("wrap", new InterruptedException("stop")),
      ),
      new HttpException(
        "missing",
        status = Some(HttpStatus.NotFound_404),
        cause = new RuntimeException("wrap", new InterruptedException("status stop")),
      ),
    )
    multiHopInterruptCases.foreach { error =>
      assert(!RetriableHubError.isRetriable(error))
      val calls = new AtomicInteger(0)
      val succeedNext = new AtomicBoolean(false)
      val gate = gated(
        2,
        RateLimiter.unlimited,
        CircuitBreaker.withFailureThreshold(1, 1),
        _ =>
          val _ = calls.incrementAndGet()
          if succeedNext.get() then ReadBody.Text("ok") else throw error,
      )
      try
        val _ = intercept[InterruptedException](gate.fetch("hub", HubUrl))
        assert(Thread.currentThread().isInterrupted)
        assert(calls.get() == 1)
      finally
        val _ = Thread.interrupted()

      succeedNext.set(true)
      assert(gate.fetch("hub", HubUrl) == HubFetch.Text("ok"))
    }
  }

  private def gated(
      maxRetry: Int,
      limiter: RateLimiter,
      breaker: CircuitBreaker,
      read: String => ReadBody,
  ): HubFetchGate =
    val gate = HubGate(breaker, limiter)
    HubFetchGate(HubFetchGate.newGates(), _ => gate, RetriableHubError.policy(maxRetry, 0, 1), read)

  private def countingFailingClient(calls: AtomicInteger, error: Throwable): HttpSyncClient =
    new HttpSyncClient:
      override def config: HttpClientConfig = HttpClientConfig()
      override def send(request: Request): Response =
        val _ = calls.incrementAndGet()
        throw error
      override def noRetry: HttpSyncClient = this
      override def withMaxRetry(maxRetry: Int): HttpSyncClient = this
      override def withConfig(config: HttpClientConfig): HttpSyncClient = this
