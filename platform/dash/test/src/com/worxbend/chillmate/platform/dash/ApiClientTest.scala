package com.worxbend.chillmate.platform.dash

import wvlet.uni.control.Retry
import wvlet.uni.http.Http
import wvlet.uni.http.HttpAsyncChannel
import wvlet.uni.http.HttpChannel
import wvlet.uni.http.HttpChannelFactory
import wvlet.uni.http.HttpClientConfig
import wvlet.uni.http.HttpContent
import wvlet.uni.http.HttpErrorCode
import wvlet.uni.http.HttpException
import wvlet.uni.http.HttpMaxRetryException
import wvlet.uni.http.HttpStatus
import wvlet.uni.http.HttpSyncClient
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.rx.Rx
import wvlet.uni.test.UniTest

import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import scala.jdk.CollectionConverters.*
import scala.util.Using
import scala.util.control.NonFatal

class ApiClientTest extends UniTest:
  test("load reads hubs and sensors from the v1 json") {
    ApiClientTest.withServer(ApiClientTest.ok) { server =>
      val view = ApiClient.load(s"http://127.0.0.1:${server.localPort}")
      val hallName = DashJsonTest.hubName("hubs/hall")
      val hall = HubCard(hallName, "http://192.168.1.20/metrics", Vector(DashJsonTest.LivingRoom))
      assert(view == DashView.Ready(Vector(hall), false))
    }
  }

  test("load reuses a supplied HttpSyncClient across calls") {
    ApiClientTest.withServer(ApiClientTest.ok) { server =>
      val origin = s"http://127.0.0.1:${server.localPort}"
      val hallName = DashJsonTest.hubName("hubs/hall")
      val expected = DashView.Ready(Vector(HubCard(hallName, "http://192.168.1.20/metrics", Vector(DashJsonTest.LivingRoom))), false)
      Using.resource(ApiClient.open()) { client =>
        assert(ApiClient.load(client, origin) == expected)
        assert(ApiClient.load(client, origin) == expected)
      }
    }
  }

  test("a missing resource becomes the problem detail") {
    ApiClientTest.withServer(_ => ApiClientTest.missing) { server =>
      val view = ApiClient.load(s"http://127.0.0.1:${server.localPort}")
      assert(view == DashView.Failed(DashFailure.Problem("The resource does not exist.")))
    }
  }

  test("a 404 with an empty body preserves the HTTP status") {
    ApiClientTest.withServer(_ => Response.notFound) { server =>
      val view = ApiClient.load(s"http://127.0.0.1:${server.localPort}")
      assert(view == DashView.Failed(DashFailure.Status(404)))
    }
  }

  test("a 500 with an empty body maps HttpMaxRetryException to HTTP status") {
    ApiClientTest.withServer(_ => Response(HttpStatus.InternalServerError_500)) { server =>
      val view = ApiClient.load(s"http://127.0.0.1:${server.localPort}")
      assert(view == DashView.Failed(DashFailure.Status(500)))
    }
  }

  test("a 500 with problem json preserves the detail across HttpMaxRetryException") {
    ApiClientTest.withServer(_ =>
      Response(HttpStatus.InternalServerError_500).withJsonContent("""{"detail":"database unavailable"}""")
    ) { server =>
      val view = ApiClient.load(s"http://127.0.0.1:${server.localPort}")
      assert(view == DashView.Failed(DashFailure.Problem("database unavailable")))
    }
  }

  test("a 502 with an empty body maps HttpMaxRetryException to HTTP status") {
    ApiClientTest.withServer(_ => Response.badGateway) { server =>
      val view = ApiClient.load(s"http://127.0.0.1:${server.localPort}")
      assert(view == DashView.Failed(DashFailure.Status(502)))
    }
  }

  test("a 503 with an empty body maps HttpMaxRetryException to HTTP status") {
    ApiClientTest.withServer(_ => Response(HttpStatus.ServiceUnavailable_503)) { server =>
      val view = ApiClient.load(s"http://127.0.0.1:${server.localPort}")
      assert(view == DashView.Failed(DashFailure.Status(503)))
    }
  }

  test("a 503 with problem json preserves the detail across HttpMaxRetryException") {
    ApiClientTest.withServer(_ =>
      Response(HttpStatus.ServiceUnavailable_503).withJsonContent("""{"detail":"maintenance"}""")
    ) { server =>
      val view = ApiClient.load(s"http://127.0.0.1:${server.localPort}")
      assert(view == DashView.Failed(DashFailure.Problem("maintenance")))
    }
  }

  test("an empty hub page yields DashView.Empty without requesting sensors") {
    val seen = new CopyOnWriteArrayList[String]()
    ApiClientTest.withServer { req =>
      seen.add(req.path)
      if req.path == "/v1/hubs" && req.query.contains("page_size=100") then ApiClientTest.json("""{"hubs":[]}""")
      else ApiClientTest.missing
    } { server =>
      val view = ApiClient.load(s"http://127.0.0.1:${server.localPort}")
      assert(view == DashView.Empty)
      assert(seen.asScala.toVector == Vector("/v1/hubs"))
    }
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
    ApiClientTest.withServer { req =>
      if req.path == "/landed" then
        landed.set(true)
        ApiClientTest.json(DashJsonTest.Hubs)
      else Response(HttpStatus.Found_302).addHeader("Location", s"http://127.0.0.1:${port.get()}/landed")
    } { server =>
      port.set(server.localPort)
      val view = ApiClient.load(s"http://127.0.0.1:${server.localPort}")
      assert(view == DashView.Failed(DashFailure.Status(302)))
      assert(!landed.get())
    }
  }

  test("an unreachable server maps to Unreachable instead of HTTP 500") {
    val closedPort = Using.resource(new ServerSocket(0))(_.getLocalPort)
    val view = ApiClient.load(s"http://127.0.0.1:$closedPort")
    assert(view == DashView.Failed(DashFailure.Unreachable))
  }

  test("an empty 200 body is rejected") {
    ApiClientTest.withServer(_ => Response.ok) { server =>
      val view = ApiClient.load(s"http://127.0.0.1:${server.localPort}")
      assert(view == DashView.Failed(DashFailure.Rejected))
    }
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
    val hallName = DashJsonTest.hubName("hubs/hall")
    val expected =
      DashView.Ready(Vector(HubCard(hallName, "http://192.168.1.20/metrics", Vector(DashJsonTest.LivingRoom))), false)
    val view = ApiClient.load(client, "http://127.0.0.1:8080")
    assert(view == expected)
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
    ApiClientTest.withServer(ApiClientTest.ok) { server =>
      val origin = Origin.parse(s"http://127.0.0.1:${server.localPort}").getOrElse(fail("valid origin"))
      val hallName = DashJsonTest.hubName("hubs/hall")
      val expected =
        DashView.Ready(Vector(HubCard(hallName, "http://192.168.1.20/metrics", Vector(DashJsonTest.LivingRoom))), false)
      assert(ApiClient.load(origin) == expected)
      Using.resource(ApiClient.open()) { client =>
        assert(ApiClient.load(client, origin) == expected)
      }
    }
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

  test("ApiClient.open configures timeouts, no redirects, no retries, and handles connection refusal cleanly") {
    val closedPort = Using.resource(new ServerSocket(0))(_.getLocalPort)
    Using.resource(ApiClient.open()) { client =>
      assert(client.config.connectTimeoutMillis == 5000L)
      assert(client.config.readTimeoutMillis == 10000L)
      assert(!client.config.followRedirects)
      assert(client.config.retryContext.maxRetry == 0)
      assert(ApiClient.load(client, s"http://127.0.0.1:$closedPort") == DashView.Failed(DashFailure.Unreachable))
    }
  }

  test("multi-byte UTF-8 payloads enforce MaxBodyBytes and MaxBodyChars caps on ByteContent and StreamContent") {
    // 3-byte UTF-8 ('\u20AC'): 500_000 chars = ~1.5 MiB (> MaxBodyChars bytes, <= MaxBodyBytes and <= MaxBodyChars chars)
    val withinBothJson = """{"hubs":[],"pad":"""" + ("\u20AC" * 500000) + """"}"""
    val withinBothBytes = withinBothJson.getBytes(StandardCharsets.UTF_8)
    assert(withinBothBytes.length > 1048576 && withinBothBytes.length.toLong <= 1048576L * 3L)
    assert(withinBothJson.length <= 1048576)

    val withinByteClient = ApiClientTest.stubClient(_ => Response.ok.withContent(HttpContent.bytes(withinBothBytes)))
    assert(ApiClient.load(withinByteClient, "http://127.0.0.1:8080") == DashView.Empty)

    val withinStreamClosed = new AtomicBoolean(false)
    val withinStream = new ByteArrayInputStream(withinBothBytes):
      override def close(): Unit =
        withinStreamClosed.set(true)
        super.close()
    val withinStreamClient = ApiClientTest.stubClient(_ =>
      Response.ok.withContent(HttpContent.stream(withinStream, withinBothBytes.length.toLong))
    )
    assert(ApiClient.load(withinStreamClient, "http://127.0.0.1:8080") == DashView.Empty)
    assert(withinStreamClosed.get())

    // 4-byte UTF-8 surrogate pair ('\uD83C\uDF21'): 524_289 emoji = 2_097_156 bytes (< MaxBodyBytes) but 1_048_578 UTF-16 chars (> MaxBodyChars)
    val overCharsUtf8 = ("\uD83C\uDF21" * 524289).getBytes(StandardCharsets.UTF_8)
    assert(overCharsUtf8.length.toLong <= 1048576L * 3L)
    val overCharsByteClient = ApiClientTest.stubClient(_ => Response.ok.withContent(HttpContent.bytes(overCharsUtf8)))
    assert(ApiClient.load(overCharsByteClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Rejected))

    val overCharsStreamClosed = new AtomicBoolean(false)
    val overCharsStream = new ByteArrayInputStream(overCharsUtf8):
      override def close(): Unit =
        overCharsStreamClosed.set(true)
        super.close()
    val overCharsStreamClient = ApiClientTest.stubClient(_ =>
      Response.ok.withContent(HttpContent.stream(overCharsStream, -1L))
    )
    assert(ApiClient.load(overCharsStreamClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Rejected))
    assert(overCharsStreamClosed.get())

    // 3-byte UTF-8 exceeding MaxBodyBytes (1_048_577 * 3 = 3_145_731 bytes > 3_145_728)
    val overBytesUtf8 = ("\u20AC" * 1048577).getBytes(StandardCharsets.UTF_8)
    assert(overBytesUtf8.length.toLong > 1048576L * 3L)
    val overBytesClient = ApiClientTest.stubClient(_ => Response.ok.withContent(HttpContent.bytes(overBytesUtf8)))
    assert(ApiClient.load(overBytesClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Rejected))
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

  test("maxRetryFailure closes response streams on non-payload branches and rejects status 200") {
    val ctx = Retry.withBackOff(maxRetry = 0)
    def trackedStream(closed: AtomicBoolean, throwOnClose: Boolean = false): HttpContent =
      val input = new ByteArrayInputStream("ignored".getBytes(StandardCharsets.UTF_8)):
        override def close(): Unit =
          closed.set(true)
          if throwOnClose then throw new IOException("close boom")
      HttpContent.stream(input, -1L)

    val ioClosed = new AtomicBoolean(false)
    val ioClient = ApiClientTest.stubClient(_ =>
      throw new HttpMaxRetryException(
        Response(HttpStatus.InternalServerError_500).withContent(trackedStream(ioClosed, throwOnClose = true)),
        ctx,
        new IOException("reset")
      )
    )
    assert(ApiClient.load(ioClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
    assert(ioClosed.get())

    val timeoutClosed = new AtomicBoolean(false)
    val timeoutClient = ApiClientTest.stubClient(_ =>
      throw new HttpMaxRetryException(
        Response(HttpStatus.InternalServerError_500).withContent(trackedStream(timeoutClosed)),
        ctx,
        new TimeoutException("timed out")
      )
    )
    assert(ApiClient.load(timeoutClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
    assert(timeoutClosed.get())

    val interruptedClosed = new AtomicBoolean(false)
    val interruptedClient = ApiClientTest.stubClient(_ =>
      throw new HttpMaxRetryException(
        Response(HttpStatus.InternalServerError_500).withContent(trackedStream(interruptedClosed)),
        ctx,
        new InterruptedException("cancelled")
      )
    )
    try
      assert(ApiClient.load(interruptedClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
      assert(interruptedClosed.get())
      assert(Thread.currentThread().isInterrupted)
    finally
      val _ = Thread.interrupted()

    val outerHttpClosed = new AtomicBoolean(false)
    val wrappedHttpClient = ApiClientTest.stubClient(_ =>
      throw new HttpMaxRetryException(
        Response(HttpStatus.InternalServerError_500).withContent(trackedStream(outerHttpClosed)),
        ctx,
        HttpException.serverError(
          "bad gateway",
          HttpStatus.BadGateway_502,
          Some(Response.badGateway.withJsonContent("""{"detail":"inner http"}"""))
        )
      )
    )
    assert(ApiClient.load(wrappedHttpClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Problem("inner http")))
    assert(outerHttpClosed.get())

    val outerRetryClosed = new AtomicBoolean(false)
    val nestedRetryClient = ApiClientTest.stubClient(_ =>
      throw new HttpMaxRetryException(
        Response(HttpStatus.InternalServerError_500).withContent(trackedStream(outerRetryClosed)),
        ctx,
        new HttpMaxRetryException(
          Response(HttpStatus.ServiceUnavailable_503).withJsonContent("""{"detail":"inner retry"}"""),
          ctx,
          new RuntimeException("inner")
        )
      )
    )
    assert(
      ApiClient.load(nestedRetryClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Problem("inner retry"))
    )
    assert(outerRetryClosed.get())

    val okClosed = new AtomicBoolean(false)
    val okRetryClient = ApiClientTest.stubClient(_ =>
      throw new HttpMaxRetryException(
        Response.ok.withContent(trackedStream(okClosed)),
        ctx,
        new RuntimeException("unexpected 200")
      )
    )
    assert(ApiClient.load(okRetryClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
    assert(okClosed.get())

    val zeroClosed = new AtomicBoolean(false)
    val zeroRetryClient = ApiClientTest.stubClient(_ =>
      throw new HttpMaxRetryException(
        Response(HttpStatus.ofCode(0)).withContent(trackedStream(zeroClosed)),
        ctx,
        new RuntimeException("zero")
      )
    )
    assert(ApiClient.load(zeroRetryClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
    assert(zeroClosed.get())

    // Shared response reference between outer HttpMaxRetryException and inner HttpException is read before closing
    val sharedCloseCount = new AtomicInteger(0)
    val sharedBody = """{"detail":"shared problem"}""".getBytes(StandardCharsets.UTF_8)
    val sharedInput = new ByteArrayInputStream(sharedBody):
      override def close(): Unit =
        val _ = sharedCloseCount.incrementAndGet()
        super.close()
    val sharedResponse = Response.badGateway.withContent(HttpContent.stream(sharedInput, sharedBody.length.toLong))
    val sharedClient = ApiClientTest.stubClient(_ =>
      throw new HttpMaxRetryException(
        sharedResponse,
        ctx,
        HttpException.serverError("bad gateway", HttpStatus.BadGateway_502, Some(sharedResponse))
      )
    )
    assert(ApiClient.load(sharedClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Problem("shared problem")))
    assert(sharedCloseCount.get() == 1)
  }

  test("payload enforces positive status, readStream guards null stream, and httpFailure rejects status 200 and restores interrupts") {
    val zeroStreamClosed = new AtomicBoolean(false)
    val zeroStream = new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)):
      override def close(): Unit = zeroStreamClosed.set(true)
    val zeroResponseClient = ApiClientTest.stubClient(_ =>
      Response(HttpStatus.ofCode(0)).withContent(HttpContent.stream(zeroStream, 2L))
    )
    assert(ApiClient.load(zeroResponseClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
    assert(zeroStreamClosed.get())

    val nullStreamOk = ApiClientTest.stubClient(_ => Response.ok.withContent(HttpContent.stream(null, -1L)))
    assert(ApiClient.load(nullStreamOk, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Rejected))

    val nullStreamErr =
      ApiClientTest.stubClient(_ => Response(HttpStatus.ServiceUnavailable_503).withContent(HttpContent.stream(null, -1L)))
    assert(ApiClient.load(nullStreamErr, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Status(503)))

    val okExClosed = new AtomicBoolean(false)
    val okExStream = new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)):
      override def close(): Unit = okExClosed.set(true)
    val okExClient = ApiClientTest.stubClient(_ =>
      throw new HttpException(
        "unexpected ok",
        HttpErrorCode.Unknown,
        Some(HttpStatus.Ok_200),
        None,
        Some(Response.ok.withContent(HttpContent.stream(okExStream, 2L))),
        null
      )
    )
    assert(ApiClient.load(okExClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
    assert(okExClosed.get())

    val okStatusOnlyClient = ApiClientTest.stubClient(_ => throw HttpException("ok status", HttpStatus.Ok_200))
    assert(ApiClient.load(okStatusOnlyClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))

    val interruptedHttpClient = ApiClientTest.stubClient(_ =>
      throw HttpException("interrupted", new InterruptedException("cancelled"))
    )
    try
      assert(ApiClient.load(interruptedHttpClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
      assert(Thread.currentThread().isInterrupted)
    finally
      val _ = Thread.interrupted()
  }

  test("SafeIoChannel normalizes blank-message IOExceptions, preserves EOFException and stack trace, handles cycles, and delegates close") {
    val delegateClosed = new AtomicInteger(0)
    val closableChannel = new DashSafeIoChannel.SafeIoChannel(new HttpChannel:
      override def send(request: Request, config: HttpClientConfig): Response = Response.ok
      override def close(): Unit =
        val _ = delegateClosed.incrementAndGet()
    )
    closableChannel.close()
    assert(delegateClosed.get() == 1)

    def invoke(error: IOException): IOException =
      val channel = new DashSafeIoChannel.SafeIoChannel(new HttpChannel:
        override def send(request: Request, config: HttpClientConfig): Response = throw error
        override def close(): Unit = ()
      )
      try
        val _ = channel.send(Request.get("http://127.0.0.1:8080/v1/hubs"), Http.client.noRetry)
        fail("expected IOException")
      catch case caught: IOException => caught

    val preserved = new SocketTimeoutException("read timed out")
    assert(invoke(preserved) eq preserved)

    val nullMsg = new IOException()
    val rewrittenNull = invoke(nullMsg)
    assert(rewrittenNull ne nullMsg)
    assert(rewrittenNull.getMessage == "IOException")
    assert(rewrittenNull.getCause == null)
    assert(rewrittenNull.getStackTrace.toVector == nullMsg.getStackTrace.toVector)

    val emptyMsg = new IOException("")
    val rewrittenEmpty = invoke(emptyMsg)
    assert(rewrittenEmpty ne emptyMsg)
    assert(rewrittenEmpty.getMessage == "IOException")
    assert(rewrittenEmpty.getCause == null)
    assert(rewrittenEmpty.getStackTrace.toVector == emptyMsg.getStackTrace.toVector)

    val anonymousIo = new IOException() {}
    assert(anonymousIo.getClass.getSimpleName.isEmpty)
    val rewrittenAnon = invoke(anonymousIo)
    assert(rewrittenAnon.getMessage == anonymousIo.getClass.getName)
    assert(rewrittenAnon.getStackTrace.toVector == anonymousIo.getStackTrace.toVector)

    val nullEof = new EOFException()
    val rewrittenNullEof = invoke(nullEof)
    assert(rewrittenNullEof.isInstanceOf[EOFException])
    assert(rewrittenNullEof.getMessage == "EOFException")
    assert(rewrittenNullEof.getStackTrace.toVector == nullEof.getStackTrace.toVector)

    val emptyEof = new EOFException("")
    val rewrittenEof = invoke(emptyEof)
    assert(rewrittenEof.isInstanceOf[EOFException])
    assert(rewrittenEof.getMessage == "EOFException")
    assert(rewrittenEof.getCause == null)
    assert(rewrittenEof.getStackTrace.toVector == emptyEof.getStackTrace.toVector)

    val blankCause = new IOException("outer context", new IOException())
    val rewrittenCause = invoke(blankCause)
    assert(rewrittenCause ne blankCause)
    assert(rewrittenCause.getMessage == "outer context")
    assert(rewrittenCause.getCause == null)
    assert(rewrittenCause.getStackTrace.toVector == blankCause.getStackTrace.toVector)

    final class CyclicIo(msg: String) extends IOException(msg):
      var next: Throwable = null
      override def getCause: Throwable = next

    val cycleA = new CyclicIo("cycle-a")
    val cycleB = new CyclicIo("cycle-b")
    cycleA.next = cycleB
    cycleB.next = cycleA
    assert(invoke(cycleA) eq cycleA)

    val blankCycleA = new CyclicIo("outer-cycle")
    val blankCycleB = new CyclicIo("")
    blankCycleA.next = blankCycleB
    blankCycleB.next = blankCycleA
    val rewrittenCycle = invoke(blankCycleA)
    assert(rewrittenCycle ne blankCycleA)
    assert(rewrittenCycle.getMessage == "outer-cycle")
    assert(rewrittenCycle.getCause == null)
  }

  test("ApiClient.withLoader parses before opening, closes synchronously on exit, and preserves primary error on close failure") {
    val openedBad = new AtomicBoolean(false)
    val badResult = ApiClient.withLoader(
      "ftp://127.0.0.1:8080",
      () => {
        openedBad.set(true)
        throw IllegalStateException("should not open")
      }
    )(load => load())
    assert(!openedBad.get())
    assert(badResult == DashView.Failed(DashFailure.BadOrigin))

    val closeCount = new AtomicInteger(0)
    val sendCount = new AtomicInteger(0)
    val stub = ApiClientTest.closableStubClient(
      _ => {
        sendCount.incrementAndGet()
        Response.ok.withJsonContent("""{"hubs":[]}""")
      },
      () => { val _ = closeCount.incrementAndGet() }
    )
    val escapedLoader = new AtomicReference[() => DashView]()
    val view = ApiClient.withLoader("http://127.0.0.1:8080", () => stub) { load =>
      escapedLoader.set(load)
      assert(closeCount.get() == 0)
      load()
    }
    assert(view == DashView.Empty)
    assert(closeCount.get() == 1)
    assert(sendCount.get() == 1)
    assert(escapedLoader.get()() == DashView.Failed(DashFailure.Unreachable))
    assert(sendCount.get() == 1)
    assert(closeCount.get() == 1)

    val primary = new IllegalStateException("use failed")
    val closeErr = new IOException("close failed")
    val failingCloseStub = ApiClientTest.closableStubClient(
      _ => Response.ok.withJsonContent("""{"hubs":[]}"""),
      () => throw closeErr
    )
    val thrown =
      try
        ApiClient.withLoader("http://127.0.0.1:8080", () => failingCloseStub)(_ => throw primary)
        None
      catch case e: Throwable => Some(e)
    assert(thrown.contains(primary))
    assert(primary.getSuppressed.toVector == Vector(closeErr))
  }

  test("ApiClient.withLoader defers client close until in-flight async loads finish and skips new loads during shutdown") {
    val started = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    val closeCount = new AtomicInteger(0)
    val sendCount = new AtomicInteger(0)
    val closedDuringSend = new AtomicBoolean(false)

    val stub = ApiClientTest.closableStubClient(
      _ => {
        sendCount.incrementAndGet()
        started.countDown()
        assert(release.await(5, TimeUnit.SECONDS))
        if closeCount.get() > 0 then closedDuringSend.set(true)
        Response.ok.withJsonContent("""{"hubs":[]}""")
      },
      () => { val _ = closeCount.incrementAndGet() }
    )

    val workerOutcome = new AtomicReference[DashView]()
    val workerDone = new CountDownLatch(1)
    val capturedLoader = new AtomicReference[() => DashView]()

    try
      ApiClient.withLoader("http://127.0.0.1:8080", () => stub) { load =>
        capturedLoader.set(load)
        val worker = new Thread(() =>
          try workerOutcome.set(load())
          finally workerDone.countDown()
        )
        worker.setDaemon(true)
        worker.start()
        assert(started.await(5, TimeUnit.SECONDS))
      }

      assert(closeCount.get() == 0)
      assert(capturedLoader.get()() == DashView.Failed(DashFailure.Unreachable))
      assert(sendCount.get() == 1)

      release.countDown()
      assert(workerDone.await(5, TimeUnit.SECONDS))
      assert(!closedDuringSend.get())
      assert(workerOutcome.get() == DashView.Empty)
      assert(closeCount.get() == 1)
    finally release.countDown()
  }

  test("multi-hop HttpMaxRetryException and statusless HttpException unwrap inner HTTP errors and close outer streams") {
    val ctx = Retry.withBackOff(maxRetry = 0)
    def trackedStream(closed: AtomicBoolean, body: String = "outer"): HttpContent =
      val bytes = body.getBytes(StandardCharsets.UTF_8)
      val input = new ByteArrayInputStream(bytes):
        override def close(): Unit =
          closed.set(true)
          super.close()
      HttpContent.stream(input, bytes.length.toLong)

    val statusOnlyOuterClosed = new AtomicBoolean(false)
    val multiHopStatusOnly = ApiClientTest.stubClient(_ =>
      throw new HttpMaxRetryException(
        Response(HttpStatus.InternalServerError_500).withContent(trackedStream(statusOnlyOuterClosed)),
        ctx,
        new RuntimeException("wrapper", HttpException.serverError("unavailable", HttpStatus.ServiceUnavailable_503))
      )
    )
    assert(ApiClient.load(multiHopStatusOnly, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Status(503)))
    assert(statusOnlyOuterClosed.get())

    val problemOuterClosed = new AtomicBoolean(false)
    val multiHopProblem = ApiClientTest.stubClient(_ =>
      throw new HttpMaxRetryException(
        Response(HttpStatus.InternalServerError_500).withContent(trackedStream(problemOuterClosed)),
        ctx,
        new RuntimeException(
          "wrapper",
          HttpException.serverError(
            "bad gateway",
            HttpStatus.BadGateway_502,
            Some(Response.badGateway.withJsonContent("""{"detail":"hopped gateway"}"""))
          )
        )
      )
    )
    assert(
      ApiClient.load(multiHopProblem, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Problem("hopped gateway"))
    )
    assert(problemOuterClosed.get())

    val connFailedNoIoOuterClosed = new AtomicBoolean(false)
    val multiHopConnFailedNoIo = ApiClientTest.stubClient(_ =>
      throw new HttpMaxRetryException(
        Response(HttpStatus.InternalServerError_500).withContent(trackedStream(connFailedNoIoOuterClosed)),
        ctx,
        new RuntimeException("wrapper", HttpException.connectionFailed("refused", new RuntimeException("no io")))
      )
    )
    assert(ApiClient.load(multiHopConnFailedNoIo, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
    assert(connFailedNoIoOuterClosed.get())

    val connFailedIoOuterClosed = new AtomicBoolean(false)
    val multiHopConnFailedIo = ApiClientTest.stubClient(_ =>
      throw new HttpMaxRetryException(
        Response(HttpStatus.InternalServerError_500).withContent(trackedStream(connFailedIoOuterClosed)),
        ctx,
        new RuntimeException("wrapper", HttpException.connectionFailed("refused", new IOException("ECONNREFUSED")))
      )
    )
    assert(ApiClient.load(multiHopConnFailedIo, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
    assert(connFailedIoOuterClosed.get())

    val statuslessTo503 = ApiClientTest.stubClient(_ =>
      throw HttpException(
        "outer statusless",
        new RuntimeException("mid", HttpException.serverError("unavailable", HttpStatus.ServiceUnavailable_503))
      )
    )
    assert(ApiClient.load(statuslessTo503, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Status(503)))

    val statuslessToProblem = ApiClientTest.stubClient(_ =>
      throw HttpException(
        "outer statusless",
        new RuntimeException(
          "mid",
          HttpException.serverError(
            "unavailable",
            HttpStatus.ServiceUnavailable_503,
            Some(Response(HttpStatus.ServiceUnavailable_503).withJsonContent("""{"detail":"inner 503"}"""))
          )
        )
      )
    )
    assert(
      ApiClient.load(statuslessToProblem, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Problem("inner 503"))
    )
  }

  test("DashSafeIoChannel preserves interrupt status and stack trace when rewriting IOException with InterruptedException cause") {
    def sendThrowing(error: IOException): Throwable =
      val factory = DashSafeIoChannel.wrapFactory(new HttpChannelFactory:
        override def newChannel: HttpChannel =
          new HttpChannel:
            override def send(request: Request, config: HttpClientConfig): Response = throw error
            override def close(): Unit = ()
        override def newAsyncChannel: HttpAsyncChannel =
          throw new UnsupportedOperationException("unused")
      )
      val channel = factory.newChannel
      try
        val _ = channel.send(Request.get("http://127.0.0.1:8080/v1/hubs"), Http.client.noRetry)
        fail("expected exception")
      catch case caught: Throwable => caught
      finally channel.close()

    val blankInterrupt = new InterruptedException()
    try
      val thrown = sendThrowing(new IOException(blankInterrupt))
      val rewritten = thrown match
        case ie: InterruptedException => ie
        case other                    => fail(s"expected InterruptedException, got $other")
      assert(rewritten ne blankInterrupt)
      assert(rewritten.getMessage == "InterruptedException")
      assert(rewritten.getCause == null)
      assert(rewritten.getStackTrace.toVector == blankInterrupt.getStackTrace.toVector)
      assert(Thread.currentThread().isInterrupted)
    finally
      val _ = Thread.interrupted()

    val namedInterrupt = new InterruptedException("cancelled")
    try
      val thrown = sendThrowing(new IOException("", namedInterrupt))
      assert(thrown eq namedInterrupt)
      assert(Thread.currentThread().isInterrupted)
    finally
      val _ = Thread.interrupted()

    val anonInterrupt = new InterruptedException() {}
    try
      val thrown = sendThrowing(new IOException("outer", new RuntimeException("wrap", anonInterrupt)))
      val rewritten = thrown match
        case ie: InterruptedException => ie
        case other                    => fail(s"expected InterruptedException, got $other")
      assert(rewritten ne anonInterrupt)
      assert(rewritten.getMessage == anonInterrupt.getClass.getName)
      assert(rewritten.getCause == null)
      assert(rewritten.getStackTrace.toVector == anonInterrupt.getStackTrace.toVector)
      assert(Thread.currentThread().isInterrupted)
    finally
      val _ = Thread.interrupted()
  }

  test("direct Retry.MaxRetryException restores interrupt status and closes attached response streams") {
    val ctx = Retry.withBackOff(maxRetry = 0)
    def trackedStream(closed: AtomicBoolean): HttpContent =
      val input = new ByteArrayInputStream("ignored".getBytes(StandardCharsets.UTF_8)):
        override def close(): Unit =
          closed.set(true)
          super.close()
      HttpContent.stream(input, 7L)

    val streamClosed = new AtomicBoolean(false)
    val retryWithStream = ApiClientTest.stubClient(_ =>
      throw Retry.MaxRetryException(
        ctx.nextRetry(
          HttpException.serverError(
            "bad gateway",
            HttpStatus.BadGateway_502,
            Some(Response.badGateway.withContent(trackedStream(streamClosed)))
          )
        )
      )
    )
    assert(ApiClient.load(retryWithStream, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
    assert(streamClosed.get())
    assert(!Thread.currentThread().isInterrupted)

    val interruptedStreamClosed = new AtomicBoolean(false)
    val retryWithInterruptAndStream = ApiClientTest.stubClient(_ =>
      throw Retry.MaxRetryException(
        ctx.nextRetry(
          new HttpException(
            "interrupted",
            HttpErrorCode.ServerError,
            Some(HttpStatus.BadGateway_502),
            None,
            Some(Response.badGateway.withContent(trackedStream(interruptedStreamClosed))),
            new InterruptedException("stop")
          )
        )
      )
    )
    try
      assert(
        ApiClient.load(retryWithInterruptAndStream, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable)
      )
      assert(interruptedStreamClosed.get())
      assert(Thread.currentThread().isInterrupted)
    finally
      val _ = Thread.interrupted()
  }

  test("ClientLease clears interrupt status during close, restores it on exit, and guards against self-suppression") {
    val sawUninterruptedOnNormalClose = new AtomicBoolean(false)
    val normalCloseCount = new AtomicInteger(0)
    val normalStub = ApiClientTest.closableStubClient(
      _ => Response.ok.withJsonContent("""{"hubs":[]}"""),
      () => {
        val _ = normalCloseCount.incrementAndGet()
        sawUninterruptedOnNormalClose.set(!Thread.currentThread().isInterrupted)
      }
    )
    try
      val view = ApiClient.withLoader("http://127.0.0.1:8080", () => normalStub) { load =>
        val result = load()
        Thread.currentThread().interrupt()
        result
      }
      assert(view == DashView.Empty)
      assert(normalCloseCount.get() == 1)
      assert(sawUninterruptedOnNormalClose.get())
      assert(Thread.currentThread().isInterrupted)
    finally
      val _ = Thread.interrupted()

    val sawUninterruptedOnErrorClose = new AtomicBoolean(false)
    val primary = new IllegalStateException("primary error")
    val closeErr = new IOException("close error")
    val errorStub = ApiClientTest.closableStubClient(
      _ => Response.ok.withJsonContent("""{"hubs":[]}"""),
      () => {
        sawUninterruptedOnErrorClose.set(!Thread.currentThread().isInterrupted)
        throw closeErr
      }
    )
    try
      val thrown =
        try
          ApiClient.withLoader("http://127.0.0.1:8080", () => errorStub) { _ =>
            Thread.currentThread().interrupt()
            throw primary
          }
          None
        catch case e: Throwable => Some(e)
      assert(thrown.contains(primary))
      assert(sawUninterruptedOnErrorClose.get())
      assert(primary.getSuppressed.toVector == Vector(closeErr))
      assert(Thread.currentThread().isInterrupted)
    finally
      val _ = Thread.interrupted()

    val shared = new IllegalStateException("same instance")
    val selfSuppressStub = ApiClientTest.closableStubClient(
      _ => Response.ok.withJsonContent("""{"hubs":[]}"""),
      () => throw shared
    )
    val selfThrown =
      try
        ApiClient.withLoader("http://127.0.0.1:8080", () => selfSuppressStub)(_ => throw shared)
        None
      catch case e: Throwable => Some(e)
    assert(selfThrown.contains(shared))
    assert(shared.getSuppressed.isEmpty)
  }

  test("2-node cyclic HttpMaxRetryException chains terminate and close discarded response streams") {
    val ctx = Retry.withBackOff(maxRetry = 0)
    final class CyclicMaxRetry(resp: Response)
        extends HttpMaxRetryException(resp, ctx, new RuntimeException("placeholder")):
      var next: Throwable = null
      override def getCause: Throwable = next

    def trackedStream(closed: AtomicBoolean, body: String = "ignored"): HttpContent =
      val bytes = body.getBytes(StandardCharsets.UTF_8)
      val input = new ByteArrayInputStream(bytes):
        override def close(): Unit =
          closed.set(true)
          super.close()
      HttpContent.stream(input, bytes.length.toLong)

    val outerClosed = new AtomicBoolean(false)
    val innerClosed = new AtomicBoolean(false)
    val cycleA = new CyclicMaxRetry(Response(HttpStatus.InternalServerError_500).withContent(trackedStream(outerClosed)))
    val cycleB = new CyclicMaxRetry(
      Response(HttpStatus.ServiceUnavailable_503).withContent(trackedStream(innerClosed, """{"detail":"cycle inner"}"""))
    )
    cycleA.next = cycleB
    cycleB.next = cycleA

    val problemClient = ApiClientTest.stubClient(_ => throw cycleA)
    assert(ApiClient.load(problemClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Problem("cycle inner")))
    assert(outerClosed.get())
    assert(innerClosed.get())

    val nullCycleOuterClosed = new AtomicBoolean(false)
    val nullA =
      new CyclicMaxRetry(Response(HttpStatus.InternalServerError_500).withContent(trackedStream(nullCycleOuterClosed)))
    val nullB = new CyclicMaxRetry(null)
    nullA.next = nullB
    nullB.next = nullA

    val nullCycleClient = ApiClientTest.stubClient(_ => throw nullA)
    assert(ApiClient.load(nullCycleClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
    assert(nullCycleOuterClosed.get())
  }

  test("wrapped 2-hop InterruptedException, IOException, TimeoutException, and Retry.MaxRetryException override synthetic 500 and error HttpException") {
    val ctx = Retry.withBackOff(maxRetry = 0)
    def trackedStream(closed: AtomicBoolean): HttpContent =
      val input = new ByteArrayInputStream("""{"detail":"should be ignored"}""".getBytes(StandardCharsets.UTF_8)):
        override def close(): Unit =
          closed.set(true)
          super.close()
      HttpContent.stream(input, -1L)

    def assertRetryOverrides(cause: Throwable, expectInterrupt: Boolean): Unit =
      val closed = new AtomicBoolean(false)
      val client = ApiClientTest.stubClient(_ =>
        throw new HttpMaxRetryException(
          Response(HttpStatus.InternalServerError_500).withContent(trackedStream(closed)),
          ctx,
          new RuntimeException("wrapper", cause)
        )
      )
      try
        assert(ApiClient.load(client, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
        assert(closed.get())
        assert(Thread.currentThread().isInterrupted == expectInterrupt)
      finally
        val _ = Thread.interrupted()

    def assertHttpOverrides(cause: Throwable, expectInterrupt: Boolean): Unit =
      val closed = new AtomicBoolean(false)
      val client = ApiClientTest.stubClient(_ =>
        throw new HttpException(
          "bad gateway",
          HttpErrorCode.ServerError,
          Some(HttpStatus.BadGateway_502),
          None,
          Some(Response.badGateway.withContent(trackedStream(closed))),
          new RuntimeException("wrapper", cause)
        )
      )
      try
        assert(ApiClient.load(client, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
        assert(closed.get())
        assert(Thread.currentThread().isInterrupted == expectInterrupt)
      finally
        val _ = Thread.interrupted()

    assertRetryOverrides(new InterruptedException("cancel"), expectInterrupt = true)
    assertRetryOverrides(new IOException("reset"), expectInterrupt = false)
    assertRetryOverrides(new TimeoutException("timed out"), expectInterrupt = false)
    assertRetryOverrides(Retry.MaxRetryException(ctx.nextRetry(new RuntimeException("exhausted"))), expectInterrupt = false)

    assertHttpOverrides(new InterruptedException("cancel"), expectInterrupt = true)
    assertHttpOverrides(new IOException("reset"), expectInterrupt = false)
    assertHttpOverrides(new TimeoutException("timed out"), expectInterrupt = false)
    assertHttpOverrides(Retry.MaxRetryException(ctx.nextRetry(new RuntimeException("exhausted"))), expectInterrupt = false)
  }

  test("nested error responses along a cause chain close all discarded streams") {
    val ctx = Retry.withBackOff(maxRetry = 0)
    def trackedStream(closed: AtomicBoolean, body: String): HttpContent =
      val bytes = body.getBytes(StandardCharsets.UTF_8)
      val input = new ByteArrayInputStream(bytes):
        override def close(): Unit =
          closed.set(true)
          super.close()
      HttpContent.stream(input, bytes.length.toLong)

    val outerClosed = new AtomicBoolean(false)
    val midClosed = new AtomicBoolean(false)
    val deepClosed = new AtomicBoolean(false)
    val deepHttp = HttpException.serverError(
      "deep",
      HttpStatus.ServiceUnavailable_503,
      Some(Response(HttpStatus.ServiceUnavailable_503).withContent(trackedStream(deepClosed, """{"detail":"deep"}""")))
    )
    val midHttp = new HttpException(
      "mid",
      HttpErrorCode.ServerError,
      Some(HttpStatus.BadGateway_502),
      None,
      Some(Response.badGateway.withContent(trackedStream(midClosed, """{"detail":"mid problem"}"""))),
      deepHttp
    )
    val nestedClient = ApiClientTest.stubClient(_ =>
      throw new HttpMaxRetryException(
        Response(HttpStatus.InternalServerError_500).withContent(trackedStream(outerClosed, "outer")),
        ctx,
        midHttp
      )
    )
    assert(ApiClient.load(nestedClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Problem("mid problem")))
    assert(outerClosed.get())
    assert(midClosed.get())
    assert(deepClosed.get())

    val httpOuterClosed = new AtomicBoolean(false)
    val httpInnerClosed = new AtomicBoolean(false)
    val wrappedInner = HttpException.serverError(
      "inner",
      HttpStatus.ServiceUnavailable_503,
      Some(Response(HttpStatus.ServiceUnavailable_503).withContent(trackedStream(httpInnerClosed, "inner")))
    )
    val directNestedHttp = new HttpException(
      "outer",
      HttpErrorCode.ServerError,
      Some(HttpStatus.BadGateway_502),
      None,
      Some(Response.badGateway.withContent(trackedStream(httpOuterClosed, """{"detail":"outer problem"}"""))),
      wrappedInner
    )
    val directNestedClient = ApiClientTest.stubClient(_ => throw directNestedHttp)
    assert(
      ApiClient.load(directNestedClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Problem("outer problem"))
    )
    assert(httpOuterClosed.get())
    assert(httpInnerClosed.get())

    val transportOuterClosed = new AtomicBoolean(false)
    val transportMidClosed = new AtomicBoolean(false)
    val transportMidHttp = new HttpException(
      "mid",
      HttpErrorCode.ServerError,
      Some(HttpStatus.BadGateway_502),
      None,
      Some(Response.badGateway.withContent(trackedStream(transportMidClosed, "mid"))),
      new IOException("deep io")
    )
    val transportNestedClient = ApiClientTest.stubClient(_ =>
      throw new HttpMaxRetryException(
        Response(HttpStatus.InternalServerError_500).withContent(trackedStream(transportOuterClosed, "outer")),
        ctx,
        transportMidHttp
      )
    )
    assert(ApiClient.load(transportNestedClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
    assert(transportOuterClosed.get())
    assert(transportMidClosed.get())
  }

  test("out-of-range HTTP statuses 99 and 600 map to Unreachable and close response streams") {
    val ctx = Retry.withBackOff(maxRetry = 0)
    def trackedStream(closed: AtomicBoolean): HttpContent =
      val input = new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)):
        override def close(): Unit =
          closed.set(true)
          super.close()
      HttpContent.stream(input, 2L)

    Seq(99, 600).foreach { invalidCode =>
      val status = HttpStatus.ofCode(invalidCode)

      val directClosed = new AtomicBoolean(false)
      val directClient = ApiClientTest.stubClient(_ => Response(status).withContent(trackedStream(directClosed)))
      assert(ApiClient.load(directClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
      assert(directClosed.get())

      val httpClosed = new AtomicBoolean(false)
      val httpClient = ApiClientTest.stubClient(_ =>
        throw new HttpException(
          s"invalid $invalidCode",
          HttpErrorCode.Unknown,
          Some(status),
          None,
          Some(Response(status).withContent(trackedStream(httpClosed))),
          null
        )
      )
      assert(ApiClient.load(httpClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
      assert(httpClosed.get())

      val statusOnlyClient = ApiClientTest.stubClient(_ => throw HttpException(s"status $invalidCode", status))
      assert(ApiClient.load(statusOnlyClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))

      val retryClosed = new AtomicBoolean(false)
      val retryClient = ApiClientTest.stubClient(_ =>
        throw new HttpMaxRetryException(
          Response(status).withContent(trackedStream(retryClosed)),
          ctx,
          new RuntimeException(s"invalid $invalidCode")
        )
      )
      assert(ApiClient.load(retryClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
      assert(retryClosed.get())
    }
  }

  test("malformed UTF-8 in 200 JSON bodies is Rejected and non-200 malformed UTF-8 falls back to HTTP status") {
    val malformedJsonBytes: Array[Byte] =
      """{"hubs":[],"pad":"""".getBytes(StandardCharsets.UTF_8) ++
        Array[Byte](0xff.toByte, '"'.toByte, '}'.toByte)

    val byteOkClient = ApiClientTest.stubClient(_ => Response.ok.withContent(HttpContent.bytes(malformedJsonBytes)))
    assert(ApiClient.load(byteOkClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Rejected))

    val streamOkClosed = new AtomicBoolean(false)
    val streamOkInput = new ByteArrayInputStream(malformedJsonBytes):
      override def close(): Unit =
        streamOkClosed.set(true)
        super.close()
    val streamOkClient = ApiClientTest.stubClient(_ =>
      Response.ok.withContent(HttpContent.stream(streamOkInput, malformedJsonBytes.length.toLong))
    )
    assert(ApiClient.load(streamOkClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Rejected))
    assert(streamOkClosed.get())

    val truncatedUtf8Bytes: Array[Byte] =
      """{"hubs":[],"pad":"""".getBytes(StandardCharsets.UTF_8) ++ Array[Byte](0xe2.toByte, 0x82.toByte)
    val truncatedStreamClosed = new AtomicBoolean(false)
    val truncatedStreamInput = new ByteArrayInputStream(truncatedUtf8Bytes):
      override def close(): Unit =
        truncatedStreamClosed.set(true)
        super.close()
    val truncatedStreamClient = ApiClientTest.stubClient(_ =>
      Response.ok.withContent(HttpContent.stream(truncatedStreamInput, truncatedUtf8Bytes.length.toLong))
    )
    assert(ApiClient.load(truncatedStreamClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Rejected))
    assert(truncatedStreamClosed.get())

    val byteErrClient = ApiClientTest.stubClient(_ =>
      Response(HttpStatus.ServiceUnavailable_503).withContent(HttpContent.bytes(malformedJsonBytes))
    )
    assert(ApiClient.load(byteErrClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Status(503)))

    val streamErrClosed = new AtomicBoolean(false)
    val streamErrInput = new ByteArrayInputStream(malformedJsonBytes):
      override def close(): Unit =
        streamErrClosed.set(true)
        super.close()
    val streamErrClient = ApiClientTest.stubClient(_ =>
      Response(HttpStatus.BadGateway_502).withContent(HttpContent.stream(streamErrInput, malformedJsonBytes.length.toLong))
    )
    assert(ApiClient.load(streamErrClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Status(502)))
    assert(streamErrClosed.get())
  }

  test("ApiClient.withLoader propagates standalone client.close() failure when use succeeds") {
    val closeErr = new IOException("standalone close failure")
    val stub = ApiClientTest.closableStubClient(
      _ => Response.ok.withJsonContent("""{"hubs":[]}"""),
      () => throw closeErr
    )
    val thrown =
      try
        val _ = ApiClient.withLoader("http://127.0.0.1:8080", () => stub)(load => load())
        None
      catch case e: Throwable => Some(e)
    assert(thrown.contains(closeErr))
    assert(closeErr.getSuppressed.isEmpty)
  }

  test("ApiClient.withLoader keeps client open until both concurrent in-flight workers finish") {
    val firstStarted = new CountDownLatch(1)
    val secondStarted = new CountDownLatch(1)
    val releaseFirst = new CountDownLatch(1)
    val releaseSecond = new CountDownLatch(1)
    val closeCount = new AtomicInteger(0)
    val sendCount = new AtomicInteger(0)
    val closedDuringSend = new AtomicBoolean(false)

    val stub = ApiClientTest.closableStubClient(
      _ => {
        val id = sendCount.incrementAndGet()
        val gate =
          if id == 1 then
            firstStarted.countDown()
            releaseFirst
          else
            secondStarted.countDown()
            releaseSecond
        assert(gate.await(5, TimeUnit.SECONDS))
        if closeCount.get() > 0 then closedDuringSend.set(true)
        Response.ok.withJsonContent("""{"hubs":[]}""")
      },
      () => { val _ = closeCount.incrementAndGet() }
    )

    val firstOutcome = new AtomicReference[DashView]()
    val secondOutcome = new AtomicReference[DashView]()
    val firstDone = new CountDownLatch(1)
    val secondDone = new CountDownLatch(1)
    val capturedLoader = new AtomicReference[() => DashView]()

    try
      ApiClient.withLoader("http://127.0.0.1:8080", () => stub) { load =>
        capturedLoader.set(load)
        val worker1 = new Thread(() =>
          try firstOutcome.set(load())
          finally firstDone.countDown()
        )
        worker1.setDaemon(true)
        worker1.start()
        assert(firstStarted.await(5, TimeUnit.SECONDS))

        val worker2 = new Thread(() =>
          try secondOutcome.set(load())
          finally secondDone.countDown()
        )
        worker2.setDaemon(true)
        worker2.start()
        assert(secondStarted.await(5, TimeUnit.SECONDS))
      }

      assert(closeCount.get() == 0)
      assert(capturedLoader.get()() == DashView.Failed(DashFailure.Unreachable))
      assert(sendCount.get() == 2)

      releaseFirst.countDown()
      assert(firstDone.await(5, TimeUnit.SECONDS))
      assert(closeCount.get() == 0)

      releaseSecond.countDown()
      assert(secondDone.await(5, TimeUnit.SECONDS))
      assert(!closedDuringSend.get())
      assert(firstOutcome.get() == DashView.Empty)
      assert(secondOutcome.get() == DashView.Empty)
      assert(closeCount.get() == 1)
    finally
      releaseFirst.countDown()
      releaseSecond.countDown()
  }

  test("ApiClient.withLoader propagates use exception while deferring close until async leased worker finishes") {
    val started = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    val closeCount = new AtomicInteger(0)
    val closedDuringSend = new AtomicBoolean(false)

    val stub = ApiClientTest.closableStubClient(
      _ => {
        started.countDown()
        assert(release.await(5, TimeUnit.SECONDS))
        if closeCount.get() > 0 then closedDuringSend.set(true)
        Response.ok.withJsonContent("""{"hubs":[]}""")
      },
      () => { val _ = closeCount.incrementAndGet() }
    )

    val workerOutcome = new AtomicReference[DashView]()
    val workerDone = new CountDownLatch(1)
    val capturedLoader = new AtomicReference[() => DashView]()
    val primary = new IllegalStateException("use threw with active lease")

    try
      val thrown =
        try
          ApiClient.withLoader("http://127.0.0.1:8080", () => stub) { load =>
            capturedLoader.set(load)
            val worker = new Thread(() =>
              try workerOutcome.set(load())
              finally workerDone.countDown()
            )
            worker.setDaemon(true)
            worker.start()
            assert(started.await(5, TimeUnit.SECONDS))
            throw primary
          }
          None
        catch case e: Throwable => Some(e)

      assert(thrown.contains(primary))
      assert(closeCount.get() == 0)
      assert(capturedLoader.get()() == DashView.Failed(DashFailure.Unreachable))

      release.countDown()
      assert(workerDone.await(5, TimeUnit.SECONDS))
      assert(!closedDuringSend.get())
      assert(workerOutcome.get() == DashView.Empty)
      assert(closeCount.get() == 1)
    finally release.countDown()
  }

  test("multi-hop HttpMaxRetryException and statusless HttpException unwrap inner HTTP errors and close outer streams") {
    val ctx = Retry.withBackOff(maxRetry = 0)
    def trackedStream(closed: AtomicBoolean, body: String = "outer"): HttpContent =
      val bytes = body.getBytes(StandardCharsets.UTF_8)
      val input = new ByteArrayInputStream(bytes):
        override def close(): Unit =
          closed.set(true)
          super.close()
      HttpContent.stream(input, bytes.length.toLong)

    val statusOnlyOuterClosed = new AtomicBoolean(false)
    val multiHopStatusOnly = ApiClientTest.stubClient(_ =>
      throw new HttpMaxRetryException(
        Response(HttpStatus.InternalServerError_500).withContent(trackedStream(statusOnlyOuterClosed)),
        ctx,
        new RuntimeException("wrapper", HttpException.serverError("unavailable", HttpStatus.ServiceUnavailable_503))
      )
    )
    assert(ApiClient.load(multiHopStatusOnly, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Status(503)))
    assert(statusOnlyOuterClosed.get())

    val problemOuterClosed = new AtomicBoolean(false)
    val multiHopProblem = ApiClientTest.stubClient(_ =>
      throw new HttpMaxRetryException(
        Response(HttpStatus.InternalServerError_500).withContent(trackedStream(problemOuterClosed)),
        ctx,
        new RuntimeException(
          "wrapper",
          HttpException.serverError(
            "bad gateway",
            HttpStatus.BadGateway_502,
            Some(Response.badGateway.withJsonContent("""{"detail":"hopped gateway"}"""))
          )
        )
      )
    )
    assert(
      ApiClient.load(multiHopProblem, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Problem("hopped gateway"))
    )
    assert(problemOuterClosed.get())

    val connFailedNoIoOuterClosed = new AtomicBoolean(false)
    val multiHopConnFailedNoIo = ApiClientTest.stubClient(_ =>
      throw new HttpMaxRetryException(
        Response(HttpStatus.InternalServerError_500).withContent(trackedStream(connFailedNoIoOuterClosed)),
        ctx,
        new RuntimeException("wrapper", HttpException.connectionFailed("refused", new RuntimeException("no io")))
      )
    )
    assert(ApiClient.load(multiHopConnFailedNoIo, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
    assert(connFailedNoIoOuterClosed.get())

    val connFailedIoOuterClosed = new AtomicBoolean(false)
    val multiHopConnFailedIo = ApiClientTest.stubClient(_ =>
      throw new HttpMaxRetryException(
        Response(HttpStatus.InternalServerError_500).withContent(trackedStream(connFailedIoOuterClosed)),
        ctx,
        new RuntimeException("wrapper", HttpException.connectionFailed("refused", new IOException("ECONNREFUSED")))
      )
    )
    assert(ApiClient.load(multiHopConnFailedIo, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
    assert(connFailedIoOuterClosed.get())

    val statuslessTo503 = ApiClientTest.stubClient(_ =>
      throw HttpException(
        "outer statusless",
        new RuntimeException("mid", HttpException.serverError("unavailable", HttpStatus.ServiceUnavailable_503))
      )
    )
    assert(ApiClient.load(statuslessTo503, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Status(503)))

    val statuslessToProblem = ApiClientTest.stubClient(_ =>
      throw HttpException(
        "outer statusless",
        new RuntimeException(
          "mid",
          HttpException.serverError(
            "unavailable",
            HttpStatus.ServiceUnavailable_503,
            Some(Response(HttpStatus.ServiceUnavailable_503).withJsonContent("""{"detail":"inner 503"}"""))
          )
        )
      )
    )
    assert(
      ApiClient.load(statuslessToProblem, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Problem("inner 503"))
    )
  }

  test("DashSafeIoChannel preserves interrupt status and stack trace when rewriting IOException with InterruptedException cause") {
    def sendThrowing(error: IOException): Throwable =
      val factory = DashSafeIoChannel.wrapFactory(new HttpChannelFactory:
        override def newChannel: HttpChannel =
          new HttpChannel:
            override def send(request: Request, config: HttpClientConfig): Response = throw error
            override def close(): Unit = ()
        override def newAsyncChannel: HttpAsyncChannel =
          throw new UnsupportedOperationException("unused")
      )
      val channel = factory.newChannel
      try
        val _ = channel.send(Request.get("http://127.0.0.1:8080/v1/hubs"), Http.client.noRetry)
        fail("expected exception")
      catch case caught: Throwable => caught
      finally channel.close()

    val blankInterrupt = new InterruptedException()
    try
      val thrown = sendThrowing(new IOException(blankInterrupt))
      val rewritten = thrown match
        case ie: InterruptedException => ie
        case other                    => fail(s"expected InterruptedException, got $other")
      assert(rewritten ne blankInterrupt)
      assert(rewritten.getMessage == "InterruptedException")
      assert(rewritten.getCause == null)
      assert(rewritten.getStackTrace.toVector == blankInterrupt.getStackTrace.toVector)
      assert(Thread.currentThread().isInterrupted)
    finally
      val _ = Thread.interrupted()

    val namedInterrupt = new InterruptedException("cancelled")
    try
      val thrown = sendThrowing(new IOException("", namedInterrupt))
      assert(thrown eq namedInterrupt)
      assert(Thread.currentThread().isInterrupted)
    finally
      val _ = Thread.interrupted()

    val anonInterrupt = new InterruptedException() {}
    try
      val thrown = sendThrowing(new IOException("outer", new RuntimeException("wrap", anonInterrupt)))
      val rewritten = thrown match
        case ie: InterruptedException => ie
        case other                    => fail(s"expected InterruptedException, got $other")
      assert(rewritten ne anonInterrupt)
      assert(rewritten.getMessage == anonInterrupt.getClass.getName)
      assert(rewritten.getCause == null)
      assert(rewritten.getStackTrace.toVector == anonInterrupt.getStackTrace.toVector)
      assert(Thread.currentThread().isInterrupted)
    finally
      val _ = Thread.interrupted()
  }

  test("direct Retry.MaxRetryException restores interrupt status and closes attached response streams") {
    val ctx = Retry.withBackOff(maxRetry = 0)
    def trackedStream(closed: AtomicBoolean): HttpContent =
      val input = new ByteArrayInputStream("ignored".getBytes(StandardCharsets.UTF_8)):
        override def close(): Unit =
          closed.set(true)
          super.close()
      HttpContent.stream(input, 7L)

    val streamClosed = new AtomicBoolean(false)
    val retryWithStream = ApiClientTest.stubClient(_ =>
      throw Retry.MaxRetryException(
        ctx.nextRetry(
          HttpException.serverError(
            "bad gateway",
            HttpStatus.BadGateway_502,
            Some(Response.badGateway.withContent(trackedStream(streamClosed)))
          )
        )
      )
    )
    assert(ApiClient.load(retryWithStream, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable))
    assert(streamClosed.get())
    assert(!Thread.currentThread().isInterrupted)

    val interruptedStreamClosed = new AtomicBoolean(false)
    val retryWithInterruptAndStream = ApiClientTest.stubClient(_ =>
      throw Retry.MaxRetryException(
        ctx.nextRetry(
          new HttpException(
            "interrupted",
            HttpErrorCode.ServerError,
            Some(HttpStatus.BadGateway_502),
            None,
            Some(Response.badGateway.withContent(trackedStream(interruptedStreamClosed))),
            new InterruptedException("stop")
          )
        )
      )
    )
    try
      assert(
        ApiClient.load(retryWithInterruptAndStream, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Unreachable)
      )
      assert(interruptedStreamClosed.get())
      assert(Thread.currentThread().isInterrupted)
    finally
      val _ = Thread.interrupted()
  }

  test("ClientLease clears interrupt status during close, restores it on exit, and guards against self-suppression") {
    val sawUninterruptedOnNormalClose = new AtomicBoolean(false)
    val normalCloseCount = new AtomicInteger(0)
    val normalStub = ApiClientTest.closableStubClient(
      _ => Response.ok.withJsonContent("""{"hubs":[]}"""),
      () => {
        val _ = normalCloseCount.incrementAndGet()
        sawUninterruptedOnNormalClose.set(!Thread.currentThread().isInterrupted)
      }
    )
    try
      val view = ApiClient.withLoader("http://127.0.0.1:8080", () => normalStub) { load =>
        val result = load()
        Thread.currentThread().interrupt()
        result
      }
      assert(view == DashView.Empty)
      assert(normalCloseCount.get() == 1)
      assert(sawUninterruptedOnNormalClose.get())
      assert(Thread.currentThread().isInterrupted)
    finally
      val _ = Thread.interrupted()

    val sawUninterruptedOnErrorClose = new AtomicBoolean(false)
    val primary = new IllegalStateException("primary error")
    val closeErr = new IOException("close error")
    val errorStub = ApiClientTest.closableStubClient(
      _ => Response.ok.withJsonContent("""{"hubs":[]}"""),
      () => {
        sawUninterruptedOnErrorClose.set(!Thread.currentThread().isInterrupted)
        throw closeErr
      }
    )
    try
      val thrown =
        try
          ApiClient.withLoader("http://127.0.0.1:8080", () => errorStub) { _ =>
            Thread.currentThread().interrupt()
            throw primary
          }
          None
        catch case e: Throwable => Some(e)
      assert(thrown.contains(primary))
      assert(sawUninterruptedOnErrorClose.get())
      assert(primary.getSuppressed.toVector == Vector(closeErr))
      assert(Thread.currentThread().isInterrupted)
    finally
      val _ = Thread.interrupted()

    val shared = new IllegalStateException("same instance")
    val selfSuppressStub = ApiClientTest.closableStubClient(
      _ => Response.ok.withJsonContent("""{"hubs":[]}"""),
      () => throw shared
    )
    val selfThrown =
      try
        ApiClient.withLoader("http://127.0.0.1:8080", () => selfSuppressStub)(_ => throw shared)
        None
      catch case e: Throwable => Some(e)
    assert(selfThrown.contains(shared))
    assert(shared.getSuppressed.isEmpty)
  }

object ApiClientTest:
  private val LoopbackHost: String = "127.0.0.1"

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
    closableStubClient(handler, () => ())

  def closableStubClient(handler: Request => Response, onClose: () => Unit): HttpSyncClient =
    new HttpSyncClient:
      override def config: HttpClientConfig = Http.client.noRetry
      override def send(request: Request): Response = handler(request)
      override def noRetry: HttpSyncClient = this
      override def withMaxRetry(maxRetry: Int): HttpSyncClient = this
      override def withConfig(newConfig: HttpClientConfig): HttpSyncClient = this
      override def close(): Unit = onClose()

  def withServer[A](handler: Request => Response)(use: wvlet.uni.http.HttpServer => A): A =
    val server = listen(handler)
    var primary: Option[Throwable] = None
    try use(server)
    catch
      case err: Throwable =>
        primary = Some(err)
        throw err
    finally stopServer(server, primary)

  def listen(handler: Request => Response): wvlet.uni.http.HttpServer =
    val server = Http.server
      .withHost(LoopbackHost)
      .withPort(0)
      .withRxHandler(request => Rx.single(handler(request)))
      .start()
    awaitReady(server)
    server

  private def awaitReady(server: wvlet.uni.http.HttpServer): Unit =
    val latch = new CountDownLatch(1)
    var primary: Option[Throwable] = None
    val ready =
      try server.whenReady.run(_ => latch.countDown())
      catch
        case err: Throwable =>
          stopServer(server, Some(err))
          throw err
    try
      if !latch.await(10, TimeUnit.SECONDS) then
        throw IllegalStateException("The platform stand-in did not bind.")
    catch
      case interrupted: InterruptedException =>
        primary = Some(interrupted)
        try stopServer(server, primary)
        finally Thread.currentThread().interrupt()
        throw interrupted
      case err: Throwable =>
        primary = Some(err)
        stopServer(server, primary)
        throw err
    finally cancelQuietly(ready, primary)

  private def stopServer(server: wvlet.uni.http.HttpServer, primary: Option[Throwable]): Unit =
    try server.stop()
    catch
      case NonFatal(stopErr) =>
        primary.fold(throw stopErr)(_.addSuppressed(stopErr))

  private def cancelQuietly(cancelable: wvlet.uni.rx.Cancelable, primary: Option[Throwable]): Unit =
    try cancelable.cancel
    catch
      case NonFatal(cancelErr) =>
        primary.fold(throw cancelErr)(_.addSuppressed(cancelErr))
