package com.worxbend.chillmate.platform.scrape

import wvlet.uni.control.Retry
import wvlet.uni.http.ContentType
import wvlet.uni.http.HttpAsyncChannel
import wvlet.uni.http.HttpChannel
import wvlet.uni.http.HttpChannelFactory
import wvlet.uni.http.HttpClientConfig
import wvlet.uni.http.HttpContent
import wvlet.uni.http.HttpException
import wvlet.uni.http.HttpMaxRetryException
import wvlet.uni.http.HttpStatus
import wvlet.uni.http.HttpSyncClient
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.io.IOPath
import wvlet.uni.test.UniTest

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.UncheckedIOException
import java.net.ConnectException
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class MetricsReadTest extends UniTest:
  private val HubUrl = "http://hub/metrics"
  private val PlainText = Some("text/plain")

  test("a failed stream read still closes the stream") {
    val closed = new AtomicBoolean(false)
    val input = new InputStream:
      override def read(): Int = throw new IOException("boom")
      override def close(): Unit = closed.set(true)
    val content = HttpContent.stream(input, 1L, None)
    val _ = intercept[IOException](MetricsRead.fromContent(PlainText, content))
    assert(closed.get())
  }

  test("an oversized body is rejected and the stream is closed") {
    val closed = new AtomicBoolean(false)
    val remaining = new AtomicInteger(MetricsRead.MaxBodyBytes + 1)
    val input = new SizedStream(remaining, closed)
    val content = HttpContent.stream(input, remaining.get().toLong, None)
    assert(MetricsRead.fromContent(PlainText, content) == ReadBody.Invalid)
    assert(closed.get())
  }

  test("text/plain is accepted and other bodies are rejected") {
    val plain = "text/plain; charset=utf-8"
    val text = MetricsRead.fromContent(Some(plain), HttpContent.bytes("ok".getBytes(StandardCharsets.UTF_8)))
    assert(text == ReadBody.Text("ok"))
    val binary = MetricsRead.fromContent(Some("application/octet-stream"), HttpContent.bytes(Array.emptyByteArray))
    assert(binary == ReadBody.Invalid)
    val broken = MetricsRead.fromContent(PlainText, HttpContent.bytes(Array[Byte](-1)))
    assert(broken == ReadBody.Invalid)
  }

  test("MetricsRead rejects non-exact text/plain tokens and closes rejected streams") {
    val okBytes = HttpContent.bytes("ok".getBytes(StandardCharsets.UTF_8))
    assert(MetricsRead.fromContent(Some("TEXT/PLAIN; version=0.0.4; charset=utf-8"), okBytes) == ReadBody.Text("ok"))
    assert(MetricsRead.fromContent(Some(" text/plain ; charset=utf-8 "), okBytes) == ReadBody.Text("ok"))
    assert(MetricsRead.fromContent(Some("text/plain-other"), okBytes) == ReadBody.Invalid)
    assert(MetricsRead.fromContent(Some("text/plain-other; charset=utf-8"), okBytes) == ReadBody.Invalid)
    assert(MetricsRead.fromContent(None, okBytes) == ReadBody.Invalid)

    val (wrongTypeClosed, wrongTypeContent) = trackedStream()
    assert(MetricsRead.fromContent(Some("text/plain-other"), wrongTypeContent) == ReadBody.Invalid)
    assert(wrongTypeClosed.get())

    val (non200Closed, non200Content) = trackedStream()
    val client = stubClient(Response(HttpStatus.ServiceUnavailable_503).withContent(non200Content))
    assert(MetricsRead.read(client, HubUrl) == ReadBody.Status(503))
    assert(non200Closed.get())

    val (dupHeaderClosed, dupHeaderContent) = trackedStream()
    val dupResponse = Response.ok
      .addHeader("Content-Type", "text/plain")
      .addHeader("Content-Type", "text/plain; charset=utf-8")
      .withContent(dupHeaderContent)
    assert(MetricsRead.read(stubClient(dupResponse), HubUrl) == ReadBody.Invalid)
    assert(dupHeaderClosed.get())
  }

  test("MetricsRead converts non-retriable HTTP exceptions to Status, rethrows retriable errors, and enforces exact body cap") {
    val retryCtx = RetriableHubError.policy(0, 0, 1)
    val nonRetriableHttp = failingClient(HttpException("missing", HttpStatus.NotFound_404))
    assert(MetricsRead.read(nonRetriableHttp, HubUrl) == ReadBody.Status(404))

    val nonRetriableMax = failingClient(
      HttpMaxRetryException(Response(HttpStatus.Gone_410), retryCtx, new Exception("gone"))
    )
    assert(MetricsRead.read(nonRetriableMax, HubUrl) == ReadBody.Status(410))

    val wrapped404 = failingClient(
      HttpMaxRetryException(
        Response(HttpStatus.InternalServerError_500),
        retryCtx,
        HttpException("missing", HttpStatus.NotFound_404),
      )
    )
    assert(MetricsRead.read(wrapped404, HubUrl) == ReadBody.Status(404))

    val wrapped410 = failingClient(
      HttpMaxRetryException(
        Response(HttpStatus.InternalServerError_500),
        retryCtx,
        HttpException("gone", HttpStatus.Gone_410),
      )
    )
    assert(MetricsRead.read(wrapped410, HubUrl) == ReadBody.Status(410))

    val retriableHttp = failingClient(HttpException("busy", HttpStatus.ServiceUnavailable_503))
    val _ = intercept[HttpException](MetricsRead.read(retriableHttp, HubUrl))

    val statuslessHttp = failingClient(HttpException("no status"))
    val _ = intercept[HttpException](MetricsRead.read(statuslessHttp, HubUrl))

    val exactBytes = Array.fill[Byte](MetricsRead.MaxBodyBytes)('a'.toByte)
    assert(MetricsRead.fromContent(PlainText, HttpContent.bytes(exactBytes)) == ReadBody.Text("a" * MetricsRead.MaxBodyBytes))
    val overBytes = Array.fill[Byte](MetricsRead.MaxBodyBytes + 1)('a'.toByte)
    assert(MetricsRead.fromContent(PlainText, HttpContent.bytes(overBytes)) == ReadBody.Invalid)

    val closed = new AtomicBoolean(false)
    val exactStream = new SizedStream(new AtomicInteger(MetricsRead.MaxBodyBytes), closed)
    MetricsRead.fromContent(PlainText, HttpContent.stream(exactStream, MetricsRead.MaxBodyBytes.toLong, None)) match
      case ReadBody.Text(text) => assert(text.length == MetricsRead.MaxBodyBytes)
      case other               => fail(s"Expected ReadBody.Text at exact cap, got $other.")
    assert(closed.get())
  }

  test("MetricsRead closes error response streams and rethrows transport or invalid-status max-retry errors") {
    val retryCtx = RetriableHubError.policy(0, 0, 1)

    val (retriableMaxClosed, retriableMaxContent) = trackedStream()
    val retriableMaxClient = failingClient(
      HttpMaxRetryException(
        Response(HttpStatus.ServiceUnavailable_503).withContent(retriableMaxContent),
        retryCtx,
        new Exception("busy"),
      )
    )
    val _ = intercept[HttpMaxRetryException](MetricsRead.read(retriableMaxClient, HubUrl))
    assert(retriableMaxClosed.get())

    val (nonRetriableMaxClosed, nonRetriableMaxContent) = trackedStream()
    val nonRetriableMaxClient = failingClient(
      HttpMaxRetryException(
        Response(HttpStatus.Gone_410).withContent(nonRetriableMaxContent),
        retryCtx,
        new Exception("gone"),
      )
    )
    assert(MetricsRead.read(nonRetriableMaxClient, HubUrl) == ReadBody.Status(410))
    assert(nonRetriableMaxClosed.get())

    val (retriableHttpClosed, retriableHttpContent) = trackedStream()
    val retriableHttpClient = failingClient(
      HttpException.serverError(
        "busy",
        HttpStatus.ServiceUnavailable_503,
        Some(Response(HttpStatus.ServiceUnavailable_503).withContent(retriableHttpContent)),
      )
    )
    val _ = intercept[HttpException](MetricsRead.read(retriableHttpClient, HubUrl))
    assert(retriableHttpClosed.get())

    val (nonRetriableHttpClosed, nonRetriableHttpContent) = trackedStream()
    val nonRetriableHttpClient = failingClient(
      HttpException.clientError(
        "missing",
        HttpStatus.NotFound_404,
        Some(Response(HttpStatus.NotFound_404).withContent(nonRetriableHttpContent)),
      )
    )
    assert(MetricsRead.read(nonRetriableHttpClient, HubUrl) == ReadBody.Status(404))
    assert(nonRetriableHttpClosed.get())

    val nullRespClient = failingClient(new HttpMaxRetryException(null, retryCtx, new RuntimeException("no response")))
    val _ = intercept[HttpMaxRetryException](MetricsRead.read(nullRespClient, HubUrl))

    val zeroStatusMaxClient = failingClient(
      HttpMaxRetryException(Response(HttpStatus.ofCode(0)), retryCtx, new RuntimeException("zero"))
    )
    val _ = intercept[HttpMaxRetryException](MetricsRead.read(zeroStatusMaxClient, HubUrl))

    val zeroStatusHttpClient = failingClient(HttpException("zero", HttpStatus.ofCode(0)))
    val _ = intercept[HttpException](MetricsRead.read(zeroStatusHttpClient, HubUrl))

    val timeoutMaxClient = failingClient(
      HttpMaxRetryException(Response(HttpStatus.BadRequest_400), retryCtx, new TimeoutException("slow"))
    )
    val _ = intercept[HttpMaxRetryException](MetricsRead.read(timeoutMaxClient, HubUrl))

    val statuslessCauseClient = failingClient(
      HttpMaxRetryException(Response(HttpStatus.NotFound_404), retryCtx, HttpException("no status"))
    )
    val _ = intercept[HttpException](MetricsRead.read(statuslessCauseClient, HubUrl))

    val (nestedInnerClosed, nestedInnerContent) = trackedStream()
    val nestedStatusClient = failingClient(
      HttpMaxRetryException(
        Response(HttpStatus.BadRequest_400),
        retryCtx,
        HttpMaxRetryException(
          Response(HttpStatus.Gone_410).withContent(nestedInnerContent),
          retryCtx,
          new Exception("gone"),
        ),
      )
    )
    assert(MetricsRead.read(nestedStatusClient, HubUrl) == ReadBody.Status(410))
    assert(nestedInnerClosed.get())

    val interruptedClient = failingClient(
      HttpMaxRetryException(Response(HttpStatus.BadRequest_400), retryCtx, new InterruptedException("stop"))
    )
    try
      val _ = intercept[InterruptedException](MetricsRead.read(interruptedClient, HubUrl))
      assert(Thread.currentThread().isInterrupted)
    finally
      val _ = Thread.interrupted()
  }

  test("MetricsRead rejects out-of-range and exception-200 status codes as transport errors and closes streams") {
    val retryCtx = RetriableHubError.policy(0, 0, 1)

    Seq(0, 99, 600).foreach { invalidCode =>
      val (closed, content) = trackedStream()
      val client = stubClient(Response(HttpStatus.ofCode(invalidCode)).withContent(content))
      val _ = intercept[IOException](MetricsRead.read(client, HubUrl))
      assert(closed.get())
    }

    val invalidErrors: Seq[Throwable] = Seq(
      HttpException("ok", HttpStatus.Ok_200),
      HttpException("low", HttpStatus.ofCode(99)),
      HttpException("high", HttpStatus.ofCode(600)),
      HttpMaxRetryException(Response(HttpStatus.Ok_200), retryCtx, new Exception("ok")),
      HttpMaxRetryException(Response(HttpStatus.ofCode(99)), retryCtx, new Exception("low")),
      HttpMaxRetryException(Response(HttpStatus.ofCode(600)), retryCtx, new Exception("high")),
    )
    invalidErrors.foreach { error =>
      val client = failingClient(error)
      val _ = intercept[Exception](MetricsRead.read(client, HubUrl))
    }
  }

  test("MetricsRead closes all nested error response streams before branching on retriability") {
    val retryCtx = RetriableHubError.policy(0, 0, 1)

    val (outerClosed, outerContent) = trackedStream(throwOnClose = true)
    val (midClosed, midContent) = trackedStream()
    val (innerClosed, innerContent) = trackedStream()
    val nestedRetriable = HttpMaxRetryException(
      Response(HttpStatus.InternalServerError_500).withContent(outerContent),
      retryCtx,
      HttpMaxRetryException(
        Response(HttpStatus.ServiceUnavailable_503).withContent(midContent),
        retryCtx,
        HttpException.serverError(
          "busy",
          HttpStatus.ServiceUnavailable_503,
          Some(Response(HttpStatus.ServiceUnavailable_503).withContent(innerContent)),
        ),
      ),
    )
    val client = failingClient(nestedRetriable)
    val _ = intercept[HttpMaxRetryException](MetricsRead.read(client, HubUrl))
    assert(outerClosed.get())
    assert(midClosed.get())
    assert(innerClosed.get())

    // Null openStream and cyclic cause chains are closed safely without throwing or looping.
    val nullStreamContent = HttpContent.stream(null: InputStream, 0L, None)
    val cyclicA = new RuntimeException("cycle-a")
    val cyclicB = HttpMaxRetryException(Response(HttpStatus.ServiceUnavailable_503).withContent(nullStreamContent), retryCtx, cyclicA)
    cyclicA.initCause(cyclicB)
    ScrapeHttpError.closeErrorResponses(cyclicB)
    assert(ScrapeHttpError.classify(cyclicB) == ScrapeHttpError.Cause.Status(503, cyclicB))

    var cycleRef: Throwable = null
    val pureCycle1 = new HttpMaxRetryException(Response(HttpStatus.ServiceUnavailable_503), retryCtx, new Exception("seed")):
      override def getCause: Throwable = cycleRef
    val pureCycle2 = new HttpException("cycle", cause = pureCycle1)
    cycleRef = pureCycle2
    assert(ScrapeHttpError.classify(pureCycle1) == ScrapeHttpError.Cause.Other(Some(pureCycle2)))
  }

  test("MetricsRead unwraps InterruptedException from HttpException and restores interrupt flag") {
    val httpInterrupt = HttpException("http interrupted", new InterruptedException("stop"))
    val client = failingClient(httpInterrupt)
    try
      val _ = intercept[InterruptedException](MetricsRead.read(client, HubUrl))
      assert(Thread.currentThread().isInterrupted)
    finally
      val _ = Thread.interrupted()
  }

  test("MetricsRead falls back to response.contentType when Content-Type header is absent") {
    val fallbackResponse = Response.ok.withContent(
      HttpContent.bytes("ok".getBytes(StandardCharsets.UTF_8), ContentType.TextPlain)
    )
    assert(fallbackResponse.headerValues("Content-Type").isEmpty)
    assert(MetricsRead.read(stubClient(fallbackResponse), HubUrl) == ReadBody.Text("ok"))

    val binaryFallback = Response.ok.withContent(
      HttpContent.bytes("ok".getBytes(StandardCharsets.UTF_8), ContentType.ApplicationOctetStream)
    )
    assert(MetricsRead.read(stubClient(binaryFallback), HubUrl) == ReadBody.Invalid)
  }

  test("guardNullIoMessages only rewrites IOExceptions with null or empty messages in the cause chain while preserving EOFException and stack trace") {
    def sendThrowing(error: Throwable): Throwable =
      val factory = MetricsRead.guardNullIoMessages(new HttpChannelFactory:
        override def newChannel: HttpChannel =
          new HttpChannel:
            override def send(request: Request, config: HttpClientConfig): Response = throw error
            override def close(): Unit = ()
        override def newAsyncChannel: HttpAsyncChannel =
          throw new UnsupportedOperationException("unused")
      )
      val channel = factory.newChannel
      try
        val _ = channel.send(Request.get(HubUrl), HttpClientConfig())
        fail("Expected IOException to be thrown.")
      catch case thrown: Throwable => thrown
      finally channel.close()

    val cleanIo = new ConnectException("connection refused")
    assert(sendThrowing(cleanIo) eq cleanIo)

    val cleanNested = new IOException("outer", new ConnectException("inner"))
    assert(sendThrowing(cleanNested) eq cleanNested)

    val cleanEof = new EOFException("premature eof")
    assert(sendThrowing(cleanEof) eq cleanEof)

    val nullMsgIo = new ConnectException()
    val rewrittenNull = sendThrowing(nullMsgIo) match
      case io: IOException => io
      case other           => fail(s"Expected IOException, got $other.")
    assert(rewrittenNull ne nullMsgIo)
    assert(rewrittenNull.getMessage == "ConnectException")
    assert(rewrittenNull.getCause == null)
    assert(rewrittenNull.getStackTrace.sameElements(nullMsgIo.getStackTrace))

    val emptyMsgIo = new IOException("")
    val rewrittenEmpty = sendThrowing(emptyMsgIo) match
      case io: IOException => io
      case other           => fail(s"Expected IOException, got $other.")
    assert(rewrittenEmpty ne emptyMsgIo)
    assert(rewrittenEmpty.getMessage == "IOException")
    assert(rewrittenEmpty.getCause == null)

    val nestedNullCause = new IOException("failed to connect", new ConnectException())
    val rewrittenNested = sendThrowing(nestedNullCause)
    assert(rewrittenNested ne nestedNullCause)
    assert(rewrittenNested.getMessage == "failed to connect")
    assert(rewrittenNested.getCause == null)
    assert(rewrittenNested.getStackTrace.sameElements(nestedNullCause.getStackTrace))

    val nullMsgEof = new EOFException()
    val rewrittenEof = sendThrowing(nullMsgEof) match
      case eof: EOFException => eof
      case other             => fail(s"Expected EOFException, got $other.")
    assert(rewrittenEof ne nullMsgEof)
    assert(rewrittenEof.getMessage == "EOFException")
    assert(rewrittenEof.getCause == null)
    assert(rewrittenEof.getStackTrace.sameElements(nullMsgEof.getStackTrace))

    val cycleA = new IOException("cycle-a")
    val cycleB = new IOException("cycle-b", cycleA)
    cycleA.initCause(cycleB)
    assert(sendThrowing(cycleA) eq cycleA)
  }

  test("MetricsRead guards null StreamContent.openStream and fast-rejects declared-oversized content without reading") {
    val nullEmpty = HttpContent.stream(null: InputStream, 0L, None)
    assert(MetricsRead.fromContent(PlainText, nullEmpty) == ReadBody.Text(""))

    val nullUnknownLength = HttpContent.stream(null: InputStream, -1L, None)
    assert(MetricsRead.fromContent(PlainText, nullUnknownLength) == ReadBody.Text(""))

    val nullAtCap = HttpContent.stream(null: InputStream, MetricsRead.MaxBodyBytes.toLong, None)
    assert(MetricsRead.fromContent(PlainText, nullAtCap) == ReadBody.Text(""))

    val nullOversized = HttpContent.stream(null: InputStream, MetricsRead.MaxBodyBytes.toLong + 1L, None)
    assert(MetricsRead.fromContent(PlainText, nullOversized) == ReadBody.Invalid)

    val readCalls = new AtomicInteger(0)
    val streamClosed = new AtomicBoolean(false)
    val unreadStream = new InputStream:
      override def read(): Int =
        val _ = readCalls.incrementAndGet()
        'a'.toInt
      override def read(buffer: Array[Byte], offset: Int, length: Int): Int =
        val _ = readCalls.incrementAndGet()
        1
      override def close(): Unit = streamClosed.set(true)
    val declaredOversizedStream = HttpContent.stream(unreadStream, MetricsRead.MaxBodyBytes.toLong + 1L, None)
    assert(MetricsRead.fromContent(PlainText, declaredOversizedStream) == ReadBody.Invalid)
    assert(readCalls.get() == 0)
    assert(streamClosed.get())

    val unknownLengthClosed = new AtomicBoolean(false)
    val unknownLengthInput = new SizedStream(new AtomicInteger(MetricsRead.MaxBodyBytes + 1), unknownLengthClosed)
    val unknownLengthOversized = HttpContent.stream(unknownLengthInput, -1L, None)
    assert(MetricsRead.fromContent(PlainText, unknownLengthOversized) == ReadBody.Invalid)
    assert(unknownLengthClosed.get())

    val declaredOversizedNonStream = HttpContent.FileContent(
      IOPath.of("/nonexistent-oversized-metrics"),
      0L,
      MetricsRead.MaxBodyBytes.toLong + 1L,
      Some(ContentType.TextPlain),
    )
    assert(MetricsRead.fromContent(PlainText, declaredOversizedNonStream) == ReadBody.Invalid)
  }

  test("ScrapeHttpError unwraps multi-hop interruptions, transport errors, and nested HTTP/retry chains") {
    val retryCtx = RetriableHubError.policy(0, 0, 1)

    val multiHopInterrupted = new InterruptedException("stop")
    val synthetic500Interrupted = HttpMaxRetryException(
      Response(HttpStatus.InternalServerError_500),
      retryCtx,
      new RuntimeException("wrap", multiHopInterrupted),
    )
    assert(ScrapeHttpError.classify(synthetic500Interrupted) == ScrapeHttpError.Cause.Interrupted(multiHopInterrupted))
    val syntheticInterruptedClient = failingClient(synthetic500Interrupted)
    try
      val _ = intercept[InterruptedException](MetricsRead.read(syntheticInterruptedClient, HubUrl))
      assert(Thread.currentThread().isInterrupted)
    finally
      val _ = Thread.interrupted()

    val statusInterrupted = new InterruptedException("status stop")
    val statusWithNestedInterrupt = new HttpException(
      "missing",
      status = Some(HttpStatus.NotFound_404),
      cause = new RuntimeException("wrap", statusInterrupted),
    )
    assert(ScrapeHttpError.classify(statusWithNestedInterrupt) == ScrapeHttpError.Cause.Interrupted(statusInterrupted))
    val statusInterruptedClient = failingClient(statusWithNestedInterrupt)
    try
      val _ = intercept[InterruptedException](MetricsRead.read(statusInterruptedClient, HubUrl))
      assert(Thread.currentThread().isInterrupted)
    finally
      val _ = Thread.interrupted()

    val nestedIo = new IOException("reset")
    val synthetic500UncheckedIo = HttpMaxRetryException(
      Response(HttpStatus.InternalServerError_500),
      retryCtx,
      new UncheckedIOException(nestedIo),
    )
    assert(ScrapeHttpError.classify(synthetic500UncheckedIo) == ScrapeHttpError.Cause.Transport(nestedIo))
    val uncheckedIoClient = failingClient(synthetic500UncheckedIo)
    val _ = intercept[HttpMaxRetryException](MetricsRead.read(uncheckedIoClient, HubUrl))

    val nestedTimeout = new TimeoutException("slow")
    val synthetic500WrappedTimeout = HttpMaxRetryException(
      Response(HttpStatus.InternalServerError_500),
      retryCtx,
      new RuntimeException("wrap", nestedTimeout),
    )
    assert(ScrapeHttpError.classify(synthetic500WrappedTimeout) == ScrapeHttpError.Cause.Transport(nestedTimeout))

    val nested410 = HttpException("gone", HttpStatus.Gone_410)
    val synthetic500Wrapped410 = HttpMaxRetryException(
      Response(HttpStatus.InternalServerError_500),
      retryCtx,
      new RuntimeException("wrap", nested410),
    )
    assert(ScrapeHttpError.classify(synthetic500Wrapped410) == ScrapeHttpError.Cause.Status(410, nested410))
    assert(MetricsRead.read(failingClient(synthetic500Wrapped410), HubUrl) == ReadBody.Status(410))

    val statuslessIo = HttpException("conn failed", nestedIo)
    assert(ScrapeHttpError.classify(statuslessIo) == ScrapeHttpError.Cause.Transport(nestedIo))
    val statuslessIoClient = failingClient(statuslessIo)
    val _ = intercept[HttpException](MetricsRead.read(statuslessIoClient, HubUrl))

    val statuslessTimeout = HttpException("timed out", nestedTimeout)
    assert(ScrapeHttpError.classify(statuslessTimeout) == ScrapeHttpError.Cause.Transport(nestedTimeout))

    val statuslessWrappedIo = HttpException("wrapped io", new UncheckedIOException(nestedIo))
    assert(ScrapeHttpError.classify(statuslessWrappedIo) == ScrapeHttpError.Cause.Transport(nestedIo))

    val statuslessNestedHttp = HttpException("outer", nested410)
    assert(ScrapeHttpError.classify(statuslessNestedHttp) == ScrapeHttpError.Cause.Status(410, nested410))
    assert(MetricsRead.read(failingClient(statuslessNestedHttp), HubUrl) == ReadBody.Status(410))

    val innerMaxRetry410 = HttpMaxRetryException(Response(HttpStatus.Gone_410), retryCtx, new Exception("gone"))
    val statuslessNestedMaxRetry = HttpException("outer", innerMaxRetry410)
    assert(ScrapeHttpError.classify(statuslessNestedMaxRetry) == ScrapeHttpError.Cause.Status(410, innerMaxRetry410))
    assert(MetricsRead.read(failingClient(statuslessNestedMaxRetry), HubUrl) == ReadBody.Status(410))

    val statuslessNestedRetryIo = HttpException("outer", Retry.MaxRetryException(retryCtx.nextRetry(nestedIo)))
    assert(ScrapeHttpError.classify(statuslessNestedRetryIo) == ScrapeHttpError.Cause.Transport(nestedIo))

    val statuslessNestedRetry410 = HttpException("outer", Retry.MaxRetryException(retryCtx.nextRetry(nested410)))
    assert(ScrapeHttpError.classify(statuslessNestedRetry410) == ScrapeHttpError.Cause.Status(410, nested410))
    assert(MetricsRead.read(failingClient(statuslessNestedRetry410), HubUrl) == ReadBody.Status(410))
  }

  test("SafeIoChannel preserves InterruptedException wrapped in IOException, falls back for anonymous IOException, and delegates close once") {
    def sendThrowing(error: Throwable): (Throwable, Int) =
      val closeCalls = new AtomicInteger(0)
      val factory = MetricsRead.guardNullIoMessages(new HttpChannelFactory:
        override def newChannel: HttpChannel =
          new HttpChannel:
            override def send(request: Request, config: HttpClientConfig): Response = throw error
            override def close(): Unit =
              val _ = closeCalls.incrementAndGet()
        override def newAsyncChannel: HttpAsyncChannel =
          throw new UnsupportedOperationException("unused")
      )
      val channel = factory.newChannel
      val thrown =
        try
          val _ = channel.send(Request.get(HubUrl), HttpClientConfig())
          fail("Expected exception to be thrown.")
        catch case error: Throwable => error
        finally channel.close()
      (thrown, closeCalls.get())

    val namedInterrupt = new InterruptedException("stop")
    try
      val (thrown, closes) = sendThrowing(new IOException("", namedInterrupt))
      assert(thrown eq namedInterrupt)
      assert(Thread.currentThread().isInterrupted)
      assert(closes == 1)
    finally
      val _ = Thread.interrupted()

    val nullMsgInterrupt = new InterruptedException()
    try
      val (thrown, closes) = sendThrowing(new IOException("request failed", nullMsgInterrupt))
      val rewritten = thrown match
        case interrupted: InterruptedException => interrupted
        case other                             => fail(s"Expected InterruptedException, got $other.")
      assert(rewritten ne nullMsgInterrupt)
      assert(rewritten.getMessage == "InterruptedException")
      assert(rewritten.getCause == null)
      assert(rewritten.getStackTrace.sameElements(nullMsgInterrupt.getStackTrace))
      assert(Thread.currentThread().isInterrupted)
      assert(closes == 1)
    finally
      val _ = Thread.interrupted()

    val anonInterrupt = new InterruptedException() {}
    try
      val (thrown, closes) = sendThrowing(new IOException("request failed", new RuntimeException("wrap", anonInterrupt)))
      val rewritten = thrown match
        case interrupted: InterruptedException => interrupted
        case other                             => fail(s"Expected InterruptedException, got $other.")
      assert(rewritten ne anonInterrupt)
      assert(rewritten.getMessage == "InterruptedException")
      assert(rewritten.getCause == null)
      assert(rewritten.getStackTrace.sameElements(anonInterrupt.getStackTrace))
      assert(Thread.currentThread().isInterrupted)
      assert(closes == 1)
    finally
      val _ = Thread.interrupted()

    val anonIo = new IOException() {}
    assert(anonIo.getClass.getSimpleName.isEmpty)
    val (anonThrown, anonCloses) = sendThrowing(anonIo)
    val rewrittenAnonIo = anonThrown match
      case io: IOException => io
      case other           => fail(s"Expected IOException, got $other.")
    assert(rewrittenAnonIo ne anonIo)
    assert(rewrittenAnonIo.getMessage == "IOException")
    assert(rewrittenAnonIo.getCause == null)
    assert(rewrittenAnonIo.getStackTrace.sameElements(anonIo.getStackTrace))
    assert(anonCloses == 1)
  }

  test("ScrapeHttpError unwraps multi-hop Retry.MaxRetryException causes and preserves cyclic statusless HttpException") {
    val retryCtx = RetriableHubError.policy(0, 0, 1)

    val nestedIo = new IOException("reset")
    val multiHopRetryIo = Retry.MaxRetryException(retryCtx.nextRetry(new RuntimeException("wrap", nestedIo)))
    assert(ScrapeHttpError.classify(multiHopRetryIo) == ScrapeHttpError.Cause.Transport(nestedIo))
    assert(RetriableHubError.isRetriable(multiHopRetryIo))

    val multiHopRetryUnchecked = Retry.MaxRetryException(retryCtx.nextRetry(new UncheckedIOException(nestedIo)))
    assert(ScrapeHttpError.classify(multiHopRetryUnchecked) == ScrapeHttpError.Cause.Transport(nestedIo))

    val nested410 = HttpException("gone", HttpStatus.Gone_410)
    val multiHopRetry410 = Retry.MaxRetryException(retryCtx.nextRetry(new RuntimeException("wrap", nested410)))
    assert(ScrapeHttpError.classify(multiHopRetry410) == ScrapeHttpError.Cause.Status(410, nested410))
    assert(!RetriableHubError.isRetriable(multiHopRetry410))

    val plainFailure = new IllegalStateException("plain")
    val nonUnwrappableRetry = Retry.MaxRetryException(retryCtx.nextRetry(plainFailure))
    assert(ScrapeHttpError.classify(nonUnwrappableRetry) == ScrapeHttpError.Cause.Other(Some(plainFailure)))

    val nullCauseRetry = new Retry.MaxRetryException(retryCtx):
      override def getCause: Throwable = null
    assert(ScrapeHttpError.classify(nullCauseRetry) == ScrapeHttpError.Cause.Other(None))

    var cycleRef: Throwable = null
    val cyclicMaxRetry = new HttpMaxRetryException(Response(HttpStatus.InternalServerError_500), retryCtx, new Exception("seed")):
      override def getCause: Throwable = cycleRef
    val cyclicStatusless = new HttpException("cyclic statusless", cause = cyclicMaxRetry)
    cycleRef = cyclicStatusless
    assert(ScrapeHttpError.classify(cyclicMaxRetry) == ScrapeHttpError.Cause.Other(Some(cyclicStatusless)))

    var selfRef: Throwable = null
    val selfCyclicHttp = new HttpException("self-cycle"):
      override def getCause: Throwable = selfRef
    selfRef = selfCyclicHttp
    assert(ScrapeHttpError.classify(selfCyclicHttp) == ScrapeHttpError.Cause.Other(Some(selfCyclicHttp)))
  }

  private def trackedStream(throwOnClose: Boolean = false): (AtomicBoolean, HttpContent) =
    val closed = new AtomicBoolean(false)
    val input = new InputStream:
      override def read(): Int = -1
      override def close(): Unit =
        closed.set(true)
        if throwOnClose then throw new IOException("close boom")
    (closed, HttpContent.stream(input, 0L, None))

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
