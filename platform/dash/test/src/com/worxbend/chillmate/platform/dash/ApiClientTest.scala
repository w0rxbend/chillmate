package com.worxbend.chillmate.platform.dash

import wvlet.uni.control.Retry
import wvlet.uni.http.Http
import wvlet.uni.http.HttpClientConfig
import wvlet.uni.http.HttpContent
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

    val oversizedBytes = new Array[Byte](1048576 + 1)
    java.util.Arrays.fill(oversizedBytes, 'a'.toByte)
    val byteClient = ApiClientTest.stubClient(_ => Response.ok.withContent(HttpContent.bytes(oversizedBytes)))
    assert(ApiClient.load(byteClient, "http://127.0.0.1:8080") == DashView.Failed(DashFailure.Rejected))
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
    server.whenReady.run(_ => latch.countDown())
    if !latch.await(10, TimeUnit.SECONDS) then
      server.stop()
      throw IllegalStateException("The platform stand-in did not bind.")
    server
