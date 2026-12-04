package chillmate.platform.http

import chillmate.platform.ApiFixture
import chillmate.platform.Loopback
import chillmate.platform.QuietFetcher
import chillmate.platform.ScriptedFetcher
import chillmate.platform.domain.*
import chillmate.platform.parse.PrometheusTextParser
import chillmate.platform.scrape.FetchAttempt
import chillmate.platform.scrape.ScrapeConfig
import chillmate.platform.store.MemoryReadingStore
import chillmate.platform.store.ReadingStore

import java.security.MessageDigest
import java.time.Instant
import wvlet.uni.control.Control
import wvlet.uni.http.ContentType
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.json.JSON
import wvlet.uni.test.UniTest

class ProblemBodyTest extends UniTest:
  test("negative page size") {
    val response = server().route(Request.get("http://127.0.0.1/v1/hubs?page_size=-1"))
    val body = ApiFixture.expectProblem(
      response,
      400,
      "INVALID_ARGUMENT",
      "invalid-argument",
      "Invalid argument",
      "page_size must be an integer greater than or equal to 0."
    )
    assert(ApiFixture.stringField(errorAt(body), "parameter") == "page_size")
  }

  test("rejected metrics url") {
    val response = server().route(
      Request
        .post("http://127.0.0.1/v1/hubs?hub_id=hall")
        .withJsonContent("""{"metrics_url":"http://example.com/other"}""")
    )
    val body = ApiFixture.expectProblem(
      response,
      400,
      "INVALID_ARGUMENT",
      "invalid-argument",
      "Invalid argument",
      "metrics_url must be an http URL with path /metrics and no userinfo."
    )
    assert(ApiFixture.stringField(errorAt(body), "pointer") == "#/metrics_url")
    assert(!response.contentAsString.getOrElse("").contains("example.com"))
  }

  test("missing resource") {
    val response = server().route(Request.get("http://127.0.0.1/v1/hubs/hall"))
    val body = ApiFixture.expectProblem(
      response,
      404,
      "NOT_FOUND",
      "not-found",
      "Not found",
      "The resource does not exist."
    )
    assert(body.get("errors").isEmpty)
  }

  test("method not allowed") {
    val response = server().route(Request.post("http://127.0.0.1/v1/hubs/hall"))
    val body = ApiFixture.expectProblem(
      response,
      405,
      "METHOD_NOT_ALLOWED",
      "method-not-allowed",
      "Method not allowed",
      "This method is not allowed on this path."
    )
    assert(body.get("errors").isEmpty)
    assert(response.header("Allow") == Some("GET, PATCH, DELETE"))
  }

  test("delete blocked by children") {
    val fetcher = new ScriptedFetcher(FetchAttempt.Loaded(200, "text/plain", ApiFixture.bytes(ApiFixture.TemperatureLine)))
    val ids = new SequenceIds
    Control.withResource(Loopback.open(new MemoryReadingStore(ids), fetcher, ApiFixture.clock, ids)) { loop =>
      val created = loop.send(
        Request
          .post(loop.url("/v1/hubs?hub_id=hall"))
          .withJsonContent("""{"metrics_url":"http://127.0.0.1/metrics"}""")
      )
      assert(created.statusCode == 201)
      assert(loop.send(Request.post(loop.url("/v1/hubs/hall:scrape"))).statusCode == 201)
      val response = loop.send(Request.delete(loop.url("/v1/hubs/hall")))
      val body = ApiFixture.expectProblem(
        response,
        400,
        "FAILED_PRECONDITION",
        "failed-precondition",
        "Failed precondition",
        "The hub still has sensors, samples, or scrapes. Retry with force=true to delete them, or leave the hub."
      )
      assert(body.get("errors").isEmpty)
    }
  }

  test("duplicate hub") {
    val live = open()
    assert(live.server.route(create("hall")).statusCode == 201)
    val again = live.server.route(create("hall"))
    val body = ApiFixture.expectProblem(
      again,
      409,
      "ALREADY_EXISTS",
      "already-exists",
      "Already exists",
      "A hub with that hub_id already exists."
    )
    assert(ApiFixture.stringField(errorAt(body), "parameter") == "hub_id")
  }

  test("idempotency key still running") {
    val live = open()
    val request = create("hall").setHeader("Idempotency-Key", ApiFixture.IdempotencyKey)
    val digest = MessageDigest.getInstance("SHA-256").digest(request.content.toContentBytes)
    live.store.claimIdempotency(
      ApiFixture.IdempotencyKey,
      request.method.name,
      request.path,
      request.query.getOrElse(""),
      digest,
      ApiFixture.clock.instant()
    )
    val response = live.server.route(request)
    ApiFixture.expectProblem(
      response,
      409,
      "ABORTED",
      "aborted",
      "Request aborted",
      "A request with this Idempotency-Key is still running."
    )
  }

  test("idempotency key reused") {
    val live = open()
    val first = create("hall").setHeader("Idempotency-Key", ApiFixture.IdempotencyKey)
    assert(live.server.route(first).statusCode == 201)
    val second = Request
      .post("http://127.0.0.1/v1/hubs?hub_id=hall")
      .withJsonContent("""{"metrics_url":"http://127.0.0.2/metrics"}""")
      .setHeader("Idempotency-Key", ApiFixture.IdempotencyKey)
    val response = live.server.route(second)
    val body = ApiFixture.expectProblem(
      response,
      422,
      "IDEMPOTENCY_KEY_REUSED",
      "idempotency-key-reused",
      "Idempotency key reused",
      "Idempotency-Key was reused with a different request."
    )
    assert(ApiFixture.stringField(errorAt(body), "parameter") == "Idempotency-Key")
  }

  test("payload too large") {
    val fat = "{\"metrics_url\":\"" + ("a" * 5000) + "\"}"
    val response = server().route(Request.post("http://127.0.0.1/v1/hubs?hub_id=hall").withJsonContent(fat))
    ApiFixture.expectProblem(
      response,
      413,
      "PAYLOAD_TOO_LARGE",
      "payload-too-large",
      "Payload too large",
      "The request body must be at most 4096 bytes."
    )
  }

  test("unsupported media type") {
    val response = server().route(
      Request
        .post("http://127.0.0.1/v1/hubs?hub_id=hall")
        .withTextContent("""{"metrics_url":"http://127.0.0.1/metrics"}""")
        .withContentType(ContentType.TextPlain)
    )
    ApiFixture.expectProblem(
      response,
      415,
      "UNSUPPORTED_MEDIA_TYPE",
      "unsupported-media-type",
      "Unsupported media type",
      "Content-Type must be application/json."
    )
  }

  test("internal") {
    val response = new PlatformServer(
      ScrapeConfig(0),
      ApiFixture.clock,
      new SequenceIds,
      new BrokenStore,
      new PrometheusTextParser(),
      new QuietFetcher()
    ).route(Request.get("http://127.0.0.1/v1/hubs"))
    ApiFixture.expectProblem(
      response,
      500,
      "INTERNAL",
      "internal",
      "Internal error",
      "The service failed. Retry if the method is safe to retry."
    )
  }

  private def server(): PlatformServer = open().server

  private def open(): Live =
    val ids = new SequenceIds
    val store = new MemoryReadingStore(ids)
    val built = new PlatformServer(
      ScrapeConfig(0),
      ApiFixture.clock,
      ids,
      store,
      new PrometheusTextParser(),
      new QuietFetcher()
    )
    Live(built, store)

  private def create(id: String): Request =
    Request
      .post(s"http://127.0.0.1/v1/hubs?hub_id=$id")
      .withJsonContent("""{"metrics_url":"http://127.0.0.1/metrics"}""")

  private def errorAt(body: JSON.JSONObject): JSON.JSONObject =
    ApiFixture.arrayField(body, "errors").head match
      case obj: JSON.JSONObject => obj
      case _                    => throw IllegalStateException("The error entry is not an object.")

private final case class Live(server: PlatformServer, store: MemoryReadingStore)

private final class BrokenStore extends ReadingStore:
  def listHubs(after: Option[String], limit: Int): Vector[HubRecord] =
    throw new IllegalStateException("store failed")

  def insertHub(hub: HubRecord, record: Option[HubRecord => IdempotencyWrite]): Either[String, HubRecord] = unused
  def findHub(id: String): Option[HubRecord] = unused
  def updateMetricsUrl(id: String, metricsUrl: String, updateTime: Instant): Option[HubRecord] = unused
  def deleteHub(id: String, force: Boolean): DeleteResult = unused
  def findSensor(hubId: String, sensorId: String): Option[SensorRecord] = unused
  def listSensors(hubId: String, after: Option[String], limit: Int): Vector[SensorRecord] = unused
  def latestSamples(hubId: String, sensorId: String): Vector[SampleRecord] = unused
  def findSample(hubId: String, sensorId: String, sampleId: String): Option[SampleRecord] = unused
  def listSamples(
      hubId: String,
      sensorId: String,
      metric: Option[String],
      start: Option[Instant],
      end: Option[Instant],
      after: Option[SampleKey],
      limit: Int
  ): Vector[SampleRecord] = unused
  def findScrape(hubId: String, scrapeId: String): Option[ScrapeRecord] = unused
  def listScrapes(hubId: String, after: Option[ScrapeKey], limit: Int): Vector[ScrapeRecord] = unused
  def commitScrape(
      hubId: String,
      scrapeId: String,
      startedAt: Instant,
      finishedAt: Instant,
      metricsUrl: String,
      httpStatus: Option[Int],
      observedAt: Instant,
      gauges: Option[Vector[GaugeSample]],
      failure: Option[String],
      record: Option[ScrapeRecord => IdempotencyWrite]
  ): ScrapeRecord = unused
  def claimIdempotency(
      key: String,
      method: String,
      path: String,
      rawQuery: String,
      bodySha256: Array[Byte],
      receivedAt: Instant
  ): IdempotencyClaim = unused
  def abandonIdempotency(key: String): Unit = ()
  def completeIdempotency(write: IdempotencyWrite): Unit = ()
  def putCursor(token: String, listName: String, fingerprint: String, sortKey: String, createdAt: Instant): Unit = ()
  def findCursor(token: String): Option[(String, String, String)] = unused

  private def unused: Nothing = throw new UnsupportedOperationException("unused")
