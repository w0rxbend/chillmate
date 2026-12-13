package com.worxbend.chillmate.platform.dash

import wvlet.uni.control.Retry
import wvlet.uni.http.Http
import wvlet.uni.http.HttpClientConfig
import wvlet.uni.http.HttpContent
import wvlet.uni.http.HttpException
import wvlet.uni.http.HttpMaxRetryException
import wvlet.uni.http.HttpStatus
import wvlet.uni.http.HttpSyncClient
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.rx.Rx
import wvlet.uni.test.UniTest

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import scala.jdk.CollectionConverters.*
import scala.util.Using

class ApiClientTest extends UniTest:
  test("load reads hubs and sensors from the v1 json") {
    val server = ApiClientTest.listen(ApiClientTest.ok)
    try
      val view = ApiClient.load(s"http://127.0.0.1:${server.localPort}")
      val hallName = DashJsonTest.hubName("hubs/hall")
      val hall = HubCard(hallName, "http://192.168.1.20/metrics", Vector(DashJsonTest.LivingRoom))
      assert(view == DashView.Ready(Vector(hall), false))
    finally server.stop()
  }

  test("load reuses a supplied HttpSyncClient across calls") {
    val server = ApiClientTest.listen(ApiClientTest.ok)
    try
      val origin = s"http://127.0.0.1:${server.localPort}"
      val hallName = DashJsonTest.hubName("hubs/hall")
      val expected = DashView.Ready(Vector(HubCard(hallName, "http://192.168.1.20/metrics", Vector(DashJsonTest.LivingRoom))), false)
      Using.resource(ApiClient.open()) { client =>
        assert(ApiClient.load(client, origin) == expected)
        assert(ApiClient.load(client, origin) == expected)
      }
    finally server.stop()
  }

  test("a missing resource becomes the problem detail") {
    val server = ApiClientTest.listen(_ => ApiClientTest.missing)
    try
      val view = ApiClient.load(s"http://127.0.0.1:${server.localPort}")
      assert(view == DashView.Failed(DashFailure.Problem("The resource does not exist.")))
    finally server.stop()
  }

  test("a 404 with an empty body preserves the HTTP status") {
    val server = ApiClientTest.listen(_ => Response.notFound)
    try
      val view = ApiClient.load(s"http://127.0.0.1:${server.localPort}")
      assert(view == DashView.Failed(DashFailure.Status(404)))
    finally server.stop()
  }

  test("a 500 with an empty body maps HttpMaxRetryException to HTTP status") {
    val server = ApiClientTest.listen(_ => Response(HttpStatus.InternalServerError_500))
    try
      val view = ApiClient.load(s"http://127.0.0.1:${server.localPort}")
      assert(view == DashView.Failed(DashFailure.Status(500)))
    finally server.stop()
  }

  test("a 500 with problem json preserves the detail across HttpMaxRetryException") {
    val server = ApiClientTest.listen(_ =>
      Response(HttpStatus.InternalServerError_500).withJsonContent("""{"detail":"database unavailable"}""")
    )
    try
      val view = ApiClient.load(s"http://127.0.0.1:${server.localPort}")
      assert(view == DashView.Failed(DashFailure.Problem("database unavailable")))
    finally server.stop()
  }

  test("a 502 with an empty body maps HttpMaxRetryException to HTTP status") {
    val server = ApiClientTest.listen(_ => Response.badGateway)
    try
      val view = ApiClient.load(s"http://127.0.0.1:${server.localPort}")
      assert(view == DashView.Failed(DashFailure.Status(502)))
    finally server.stop()
  }

  test("a 503 with an empty body maps HttpMaxRetryException to HTTP status") {
    val server = ApiClientTest.listen(_ => Response(HttpStatus.ServiceUnavailable_503))
    try
      val view = ApiClient.load(s"http://127.0.0.1:${server.localPort}")
      assert(view == DashView.Failed(DashFailure.Status(503)))
    finally server.stop()
  }

  test("a 503 with problem json preserves the detail across HttpMaxRetryException") {
    val server = ApiClientTest.listen(_ =>
      Response(HttpStatus.ServiceUnavailable_503).withJsonContent("""{"detail":"maintenance"}""")
    )
    try
      val view = ApiClient.load(s"http://127.0.0.1:${server.localPort}")
      assert(view == DashView.Failed(DashFailure.Problem("maintenance")))
    finally server.stop()
  }

  test("an empty hub page yields DashView.Empty without requesting sensors") {
    val seen = new CopyOnWriteArrayList[String]()
    val server = ApiClientTest.listen { req =>
      seen.add(req.path)
      if req.path == "/v1/hubs" && req.query.contains("page_size=100") then ApiClientTest.json("""{"hubs":[]}""")
      else ApiClientTest.missing
    }
    try
      val view = ApiClient.load(s"http://127.0.0.1:${server.localPort}")
      assert(view == DashView.Empty)
      assert(seen.asScala.toVector == Vector("/v1/hubs"))
    finally server.stop()
  }

  test("an empty hub page with a next page token stays Ready with hasMore true") {
    val client = ApiClientTest.stubClient { req =>
      if req.uri == "http://127.0.0.1:8080/v1/hubs?page_size=100" then
        ApiClientTest.json("""{"hubs":[],"next_page_token":"p2"}""")
      else ApiClientTest.missing
    }
    assert(ApiClient.load(client, "http://127.0.0.1:8080") == DashView.Ready(Vector.empty, true))
  }

  test("multi-hub load stops on the first sensor failure without fetching later hubs") {
    val seen = new CopyOnWriteArrayList[String]()
    val threeHubs =
      """{"hubs":[
        |{"name":"hubs/hall","metrics_url":"http://192.168.1.20/metrics"},
        |{"name":"hubs/loft","metrics_url":"http://192.168.1.21/metrics"},
        |{"name":"hubs/cellar","metrics_url":"http://192.168.1.22/metrics"}
        |]}""".stripMargin
    val client = ApiClientTest.stubClient { req =>
      seen.add(req.uri)
      req.uri match
        case "http://127.0.0.1:8080/v1/hubs?page_size=100"              => ApiClientTest.json(threeHubs)
        case "http://127.0.0.1:8080/v1/hubs/hall/sensors?page_size=100" => ApiClientTest.json(DashJsonTest.Sensors)
        case "http://127.0.0.1:8080/v1/hubs/loft/sensors?page_size=100" => Response(HttpStatus.ServiceUnavailable_503)
        case _                                                          => ApiClientTest.missing
    }
    val view = ApiClient.load(client, "http://127.0.0.1:8080")
    assert(view == DashView.Failed(DashFailure.Status(503)))
    assert(
      seen.asScala.toVector == Vector(
        "http://127.0.0.1:8080/v1/hubs?page_size=100",
        "http://127.0.0.1:8080/v1/hubs/hall/sensors?page_size=100",
        "http://127.0.0.1:8080/v1/hubs/loft/sensors?page_size=100"
      )
    )
  }

  test("sensor next_page_token propagates hasMore to DashView.Ready") {
    val sensorsWithMore =
      """{"sensors":[{"name":"hubs/hall/sensors/living-room","display_name":"living-room",
        |"mac":"A4:C1:38:02:83:F4","latest_samples":[
        |{"name":"hubs/hall/sensors/living-room/samples/1","metric":"mijia_temperature_celsius","value":23.4,
        |"observed_at":"2026-12-03T00:00:00Z","scrape":"hubs/hall/scrapes/1"}
        |]}],"next_page_token":"next-sensor-page"}""".stripMargin
    val client = ApiClientTest.stubClient { req =>
      req.uri match
        case "http://127.0.0.1:8080/v1/hubs?page_size=100"              => ApiClientTest.json(DashJsonTest.Hubs)
        case "http://127.0.0.1:8080/v1/hubs/hall/sensors?page_size=100" => ApiClientTest.json(sensorsWithMore)
        case _                                                          => ApiClientTest.missing
    }
    val hallName = DashJsonTest.hubName("hubs/hall")
    val expectedSensor = SensorCard(
      "living-room",
      "A4:C1:38:02:83:F4",
      Vector(GaugeReading("mijia_temperature_celsius", "23.4"))
    )
    val expected = DashView.Ready(Vector(HubCard(hallName, "http://192.168.1.20/metrics", Vector(expectedSensor))), true)
    assert(ApiClient.load(client, "http://127.0.0.1:8080") == expected)
  }

  test("a 302 redirect is not followed and returns HTTP 302") {
    val landed = new AtomicBoolean(false)
    val port = new AtomicInteger(0)
    val server = ApiClientTest.listen { req =>
      if req.path == "/landed" then
        landed.set(true)
        ApiClientTest.json(DashJsonTest.Hubs)
      else Response(HttpStatus.Found_302).addHeader("Location", s"http://127.0.0.1:${port.get()}/landed")
    }
    try
      port.set(server.localPort)
      val view = ApiClient.load(s"http://127.0.0.1:${server.localPort}")
      assert(view == DashView.Failed(DashFailure.Status(302)))
      assert(!landed.get())
    finally server.stop()
  }

  test("an unreachable server maps to Unreachable instead of HTTP 500") {
    val closedPort = Using.resource(new ServerSocket(0))(_.getLocalPort)
    val view = ApiClient.load(s"http://127.0.0.1:$closedPort")
    assert(view == DashView.Failed(DashFailure.Unreachable))
  }

  test("an empty 200 body is rejected") {
    val server = ApiClientTest.listen(_ => Response.ok)
    try
      val view = ApiClient.load(s"http://127.0.0.1:${server.localPort}")
      assert(view == DashView.Failed(DashFailure.Rejected))
    finally server.stop()
  }

  test("HttpMaxRetryException without a response maps to Unreachable") {
    val ctx = Retry.withBackOff(maxRetry = 0)
    val client = ApiClientTest.stubClient(_ => throw new HttpMaxRetryException(null, ctx, new RuntimeException("failed")))
    assert(ApiClient.load(client, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
  }

  test("HttpMaxRetryException with an IOException cause maps to Unreachable despite synthetic 500 response") {
    val ctx = Retry.withBackOff(maxRetry = 0)
    val client = ApiClientTest.stubClient(_ =>
      throw new HttpMaxRetryException(
        Response(HttpStatus.InternalServerError_500),
        ctx,
        new IOException("connection reset")
      )
    )
    assert(ApiClient.load(client, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
  }

  test("direct IOException from client maps to Unreachable") {
    val client = ApiClientTest.stubClient(_ => throw new IOException("socket closed"))
    assert(ApiClient.load(client, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
  }

  test("HttpMaxRetryException with a direct response maps its status") {
    val ctx = Retry.withBackOff(maxRetry = 0)
    Seq(
      (Response(HttpStatus.InternalServerError_500), 500),
      (Response.badGateway, 502),
      (Response(HttpStatus.ServiceUnavailable_503), 503)
    ).foreach { (resp, expectedCode) =>
      val client = ApiClientTest.stubClient(_ =>
        throw new HttpMaxRetryException(resp, ctx, new RuntimeException("upstream"))
      )
      assert(ApiClient.load(client, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Status(expectedCode)))
    }
  }

  test("malformed JSON on hubs or sensors is Rejected") {
    val badHubs = ApiClientTest.stubClient(_ => Response.ok.withJsonContent("{not-json"))
    assert(ApiClient.load(badHubs, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Rejected))

    val badSensors = ApiClientTest.stubClient { req =>
      req.uri match
        case "http://127.0.0.1:8080/v1/hubs?page_size=100"              => ApiClientTest.json(DashJsonTest.Hubs)
        case "http://127.0.0.1:8080/v1/hubs/hall/sensors?page_size=100" => Response.ok.withJsonContent("""{"sensors":"nope"}""")
        case _                                                          => ApiClientTest.missing
    }
    assert(ApiClient.load(badSensors, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Rejected))
  }

  test("oversized TextContent and ByteContent are Rejected") {
    val oversizedText = "a" * (1048576 + 1)
    val textClient = ApiClientTest.stubClient(_ => Response.ok.withContent(HttpContent.text(oversizedText)))
    assert(ApiClient.load(textClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Rejected))

    val overCharCapBytes = new Array[Byte](1048576 + 1)
    java.util.Arrays.fill(overCharCapBytes, 'a'.toByte)
    val overCharCapClient = ApiClientTest.stubClient(_ => Response.ok.withContent(HttpContent.bytes(overCharCapBytes)))
    assert(ApiClient.load(overCharCapClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Rejected))

    val overByteCapBytes = new Array[Byte](1048576 * 3 + 1)
    java.util.Arrays.fill(overByteCapBytes, 'a'.toByte)
    val overByteCapClient = ApiClientTest.stubClient(_ => Response.ok.withContent(HttpContent.bytes(overByteCapBytes)))
    assert(ApiClient.load(overByteCapClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Rejected))

    val emptyBytesClient = ApiClientTest.stubClient(_ => Response.ok.withContent(HttpContent.bytes(Array.emptyByteArray)))
    assert(ApiClient.load(emptyBytesClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Rejected))
  }

  test("StreamContent with declared length over the byte cap is Rejected and closed without reading") {
    val bytesRead = new AtomicLong(0L)
    val closed = new AtomicBoolean(false)
    val input = new InputStream:
      override def read(): Int =
        bytesRead.incrementAndGet()
        'a'
      override def close(): Unit = closed.set(true)

    val overCapLength = 1048576L * 3L + 1L
    val client = ApiClientTest.stubClient(_ => Response.ok.withContent(HttpContent.stream(input, overCapLength)))
    assert(ApiClient.load(client, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Rejected))
    assert(closed.get())
    assert(bytesRead.get() == 0L)
  }

  test("StreamContent reads valid json and closes the stream") {
    val closed = new AtomicInteger(0)
    val client = ApiClientTest.stubClient { req =>
      val payload = req.uri match
        case "http://127.0.0.1:8080/v1/hubs?page_size=100"              => DashJsonTest.Hubs
        case "http://127.0.0.1:8080/v1/hubs/hall/sensors?page_size=100" => DashJsonTest.Sensors
        case _                                                          => throw IllegalStateException(s"unexpected request: ${req.uri}")
      val bytes = payload.getBytes(StandardCharsets.UTF_8)
      val input = new ByteArrayInputStream(bytes):
        override def close(): Unit =
          closed.incrementAndGet()
          super.close()
      Response.ok.withContent(HttpContent.stream(input, bytes.length.toLong))
    }
    val view = ApiClient.load(client, "http://127.0.0.1:8080")
    assert(view.isInstanceOf[DashView.Ready])
    assert(closed.get() == 2)
  }

  test("oversized StreamContent is rejected without reading the entire stream") {
    val bytesRead = new AtomicLong(0L)
    val closed = new AtomicBoolean(false)
    val unbounded = new InputStream:
      override def read(): Int =
        bytesRead.incrementAndGet()
        'a'
      override def read(b: Array[Byte], off: Int, len: Int): Int =
        java.util.Arrays.fill(b, off, off + len, 'a'.toByte)
        bytesRead.addAndGet(len.toLong)
        len
      override def close(): Unit =
        closed.set(true)

    val client = ApiClientTest.stubClient(_ => Response.ok.withContent(HttpContent.stream(unbounded, -1L)))
    val view = ApiClient.load(client, "http://127.0.0.1:8080")
    assert(view == DashView.Failed(DashFailure.Rejected))
    assert(closed.get())
    assert(bytesRead.get() < 2L * 1024L * 1024L)
  }

  test("a refused origin is not requested") {
    val view = ApiClient.load("http://user:secret@127.0.0.1:8080")
    assert(view == DashView.Failed(DashFailure.BadOrigin))

    val calls = new AtomicInteger(0)
    val client = ApiClientTest.stubClient { _ =>
      calls.incrementAndGet()
      ApiClientTest.json(DashJsonTest.Hubs)
    }
    assert(ApiClient.load(client, "http://user:secret@127.0.0.1:8080") == DashView.Failed(DashFailure.BadOrigin))
    assert(calls.get() == 0)
  }

  test("load accepts a pre-parsed Origin with or without a supplied client") {
    val server = ApiClientTest.listen(ApiClientTest.ok)
    try
      val origin = Origin.parse(s"http://127.0.0.1:${server.localPort}").getOrElse(fail("valid origin"))
      val hallName = DashJsonTest.hubName("hubs/hall")
      val expected =
        DashView.Ready(Vector(HubCard(hallName, "http://192.168.1.20/metrics", Vector(DashJsonTest.LivingRoom))), false)
      assert(ApiClient.load(origin) == expected)
      Using.resource(ApiClient.open()) { client =>
        assert(ApiClient.load(client, origin) == expected)
      }
    finally server.stop()
  }

  test("IOException while reading an error-response StreamContent returns Unreachable and closes stream") {
    def failingStream(closed: AtomicBoolean): HttpContent =
      val stream = new InputStream:
        override def read(): Int = throw new IOException("truncated stream")
        override def close(): Unit = closed.set(true)
      HttpContent.stream(stream, -1L)

    val directClosed = new AtomicBoolean(false)
    val directClient = ApiClientTest.stubClient(_ =>
      Response(HttpStatus.BadGateway_502).withContent(failingStream(directClosed))
    )
    assert(ApiClient.load(directClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
    assert(directClosed.get())

    val httpClosed = new AtomicBoolean(false)
    val httpClient = ApiClientTest.stubClient(_ =>
      throw HttpException.serverError(
        "bad gw",
        HttpStatus.BadGateway_502,
        Some(Response(HttpStatus.BadGateway_502).withContent(failingStream(httpClosed)))
      )
    )
    assert(ApiClient.load(httpClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
    assert(httpClosed.get())

    val retryClosed = new AtomicBoolean(false)
    val ctx = Retry.withBackOff(maxRetry = 0)
    val retryClient = ApiClientTest.stubClient(_ =>
      throw new HttpMaxRetryException(
        Response(HttpStatus.ServiceUnavailable_503).withContent(failingStream(retryClosed)),
        ctx,
        new RuntimeException("upstream")
      )
    )
    assert(ApiClient.load(retryClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
    assert(retryClosed.get())
  }

  test("oversized non-200 responses preserve their HTTP status") {
    val oversizedText = "x" * (1048576 + 1)
    val badGatewayClient = ApiClientTest.stubClient(_ =>
      Response.badGateway.withContent(HttpContent.text(oversizedText))
    )
    assert(ApiClient.load(badGatewayClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Status(502)))

    val overByteCapBytes = new Array[Byte](1048576 * 3 + 1)
    java.util.Arrays.fill(overByteCapBytes, 'x'.toByte)
    val byteErrorClient = ApiClientTest.stubClient(_ =>
      Response(HttpStatus.InternalServerError_500).withContent(HttpContent.bytes(overByteCapBytes))
    )
    assert(ApiClient.load(byteErrorClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Status(500)))

    val ctx = Retry.withBackOff(maxRetry = 0)
    val closed = new AtomicBoolean(false)
    val overCapStream = new InputStream:
      override def read(): Int = 'x'
      override def close(): Unit = closed.set(true)
    val retryClient = ApiClientTest.stubClient(_ =>
      throw new HttpMaxRetryException(
        Response(HttpStatus.ServiceUnavailable_503).withContent(HttpContent.stream(overCapStream, 1048576L * 3L + 1L)),
        ctx,
        new RuntimeException("upstream")
      )
    )
    assert(ApiClient.load(retryClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Status(503)))
    assert(closed.get())
  }

  test("direct HttpException maps problem JSON, empty body, status-only, and statusless failures") {
    val problemClient = ApiClientTest.stubClient(_ =>
      throw HttpException.serverError(
        "upstream",
        HttpStatus.BadGateway_502,
        Some(Response.badGateway.withJsonContent("""{"detail":"gateway problem"}"""))
      )
    )
    assert(ApiClient.load(problemClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Problem("gateway problem")))

    val emptyBodyClient = ApiClientTest.stubClient(_ =>
      throw HttpException.serverError(
        "bad request",
        HttpStatus.BadRequest_400,
        Some(Response(HttpStatus.BadRequest_400))
      )
    )
    assert(ApiClient.load(emptyBodyClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Status(400)))

    val statusOnlyClient = ApiClientTest.stubClient(_ =>
      throw HttpException.serverError("unavailable", HttpStatus.ServiceUnavailable_503)
    )
    assert(ApiClient.load(statusOnlyClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Status(503)))

    val connectionFailedClient = ApiClientTest.stubClient(_ =>
      throw HttpException.connectionFailed("refused", new IOException("ECONNREFUSED"))
    )
    assert(ApiClient.load(connectionFailedClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))

    val zeroStatusClient = ApiClientTest.stubClient(_ => throw HttpException("zero", HttpStatus.ofCode(0)))
    assert(ApiClient.load(zeroStatusClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
  }

  test("nested HttpMaxRetryException unwraps inner retry, HttpException, and IOException causes") {
    val ctx = Retry.withBackOff(maxRetry = 0)

    val nestedProblem = ApiClientTest.stubClient(_ =>
      throw new HttpMaxRetryException(
        Response(HttpStatus.InternalServerError_500),
        ctx,
        new HttpMaxRetryException(
          Response(HttpStatus.ServiceUnavailable_503).withJsonContent("""{"detail":"inner outage"}"""),
          ctx,
          new RuntimeException("inner")
        )
      )
    )
    assert(ApiClient.load(nestedProblem, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Problem("inner outage")))

    val nestedIo = ApiClientTest.stubClient(_ =>
      throw new HttpMaxRetryException(
        Response(HttpStatus.InternalServerError_500),
        ctx,
        new HttpMaxRetryException(
          Response(HttpStatus.InternalServerError_500),
          ctx,
          new IOException("reset by peer")
        )
      )
    )
    assert(ApiClient.load(nestedIo, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))

    val wrappedHttp = ApiClientTest.stubClient(_ =>
      throw new HttpMaxRetryException(
        Response(HttpStatus.InternalServerError_500),
        ctx,
        HttpException.serverError(
          "bad gateway",
          HttpStatus.BadGateway_502,
          Some(Response.badGateway.withJsonContent("""{"detail":"via http exception"}"""))
        )
      )
    )
    assert(
      ApiClient.load(wrappedHttp, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Problem("via http exception"))
    )

    val zeroStatusRetry = ApiClientTest.stubClient(_ =>
      throw new HttpMaxRetryException(Response(HttpStatus.ofCode(0)), ctx, new RuntimeException("zero"))
    )
    assert(ApiClient.load(zeroStatusRetry, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
  }

  test("direct and wrapped InterruptedException restore interrupt status and map to Unreachable") {
    val directClient = ApiClientTest.stubClient(_ => throw new InterruptedException("cancelled"))
    try
      assert(ApiClient.load(directClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
      assert(Thread.currentThread().isInterrupted)
    finally
      val _ = Thread.interrupted()

    val ctx = Retry.withBackOff(maxRetry = 0)
    val wrappedClient = ApiClientTest.stubClient(_ =>
      throw new HttpMaxRetryException(
        Response(HttpStatus.InternalServerError_500),
        ctx,
        new InterruptedException("wrapped cancel")
      )
    )
    try
      assert(ApiClient.load(wrappedClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
      assert(Thread.currentThread().isInterrupted)
    finally
      val _ = Thread.interrupted()
  }

  test("empty and exact-cap StreamContent respect the byte and character boundaries and close streams") {
    val emptyClosed = new AtomicBoolean(false)
    val emptyInput = new ByteArrayInputStream(Array.emptyByteArray):
      override def close(): Unit =
        emptyClosed.set(true)
        super.close()
    val emptyClient = ApiClientTest.stubClient(_ => Response.ok.withContent(HttpContent.stream(emptyInput, 0L)))
    assert(ApiClient.load(emptyClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Rejected))
    assert(emptyClosed.get())

    val prefix = """{"hubs":[]}"""
    val exactCapPayload = prefix + (" " * (1048576 - prefix.length))
    assert(exactCapPayload.length == 1048576)
    val exactBytes = exactCapPayload.getBytes(StandardCharsets.UTF_8)
    val exactClosed = new AtomicBoolean(false)
    val exactInput = new ByteArrayInputStream(exactBytes):
      override def close(): Unit =
        exactClosed.set(true)
        super.close()
    val exactClient = ApiClientTest.stubClient(_ =>
      Response.ok.withContent(HttpContent.stream(exactInput, exactBytes.length.toLong))
    )
    assert(ApiClient.load(exactClient, "http://127.0.0.1:8080") == DashView.Empty)
    assert(exactClosed.get())

    val overCapBytes = (exactCapPayload + " ").getBytes(StandardCharsets.UTF_8)
    val overClosed = new AtomicBoolean(false)
    val overInput = new ByteArrayInputStream(overCapBytes):
      override def close(): Unit =
        overClosed.set(true)
        super.close()
    val overClient = ApiClientTest.stubClient(_ => Response.ok.withContent(HttpContent.stream(overInput, -1L)))
    assert(ApiClient.load(overClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Rejected))
    assert(overClosed.get())
  }

  test("ApiClient.open configures timeouts, no redirects, no retries, and safe IO channel") {
    Using.resource(ApiClient.open()) { client =>
      assert(client.config.connectTimeoutMillis == 5000L)
      assert(client.config.readTimeoutMillis == 10000L)
      assert(!client.config.followRedirects)
      assert(client.config.retryContext.maxRetry == 0)
      assert(client.config.channelFactory.getClass.getSimpleName == "SafeIoChannelFactory")
    }
  }

  test("direct and retried TimeoutException map to Unreachable") {
    val directClient = ApiClientTest.stubClient(_ => throw new TimeoutException("read timed out"))
    assert(ApiClient.load(directClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))

    val ctx = Retry.withBackOff(maxRetry = 0)
    val retriedClient = ApiClientTest.stubClient(_ =>
      throw new HttpMaxRetryException(
        Response(HttpStatus.InternalServerError_500),
        ctx,
        new TimeoutException("request timed out")
      )
    )
    assert(ApiClient.load(retriedClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
  }

object ApiClientTest:
  def ok(request: Request): Response =
    (request.path, request.query) match
      case ("/v1/hubs", Some("page_size=100"))              => json(DashJsonTest.Hubs)
      case ("/v1/hubs/hall/sensors", Some("page_size=100")) => json(DashJsonTest.Sensors)
      case _                                                => missing

  def json(body: String): Response =
    Response.ok.withJsonContent(body)

  def missing: Response =
    Response.notFound("""{"detail":"The resource does not exist."}""")

  def stubClient(handler: Request => Response): HttpSyncClient =
    new HttpSyncClient:
      override def config: HttpClientConfig = Http.client.noRetry
      override def send(request: Request): Response = handler(request)
      override def noRetry: HttpSyncClient = this
      override def withMaxRetry(maxRetry: Int): HttpSyncClient = this
      override def withConfig(newConfig: HttpClientConfig): HttpSyncClient = this

  def listen(handler: Request => Response): wvlet.uni.http.HttpServer =
    val server = Http.server.withPort(0).withRxHandler(request => Rx.single(handler(request))).start()
    val latch = new CountDownLatch(1)
    val ready = server.whenReady.run(_ => latch.countDown())
    try
      if !latch.await(10, TimeUnit.SECONDS) then
        server.stop()
        throw IllegalStateException("The platform stand-in did not bind.")
      server
    finally ready.cancel
