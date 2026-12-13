package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.ApiFixture
import com.worxbend.chillmate.platform.Loopback
import com.worxbend.chillmate.platform.ProblemShape
import com.worxbend.chillmate.platform.QuietFetcher
import com.worxbend.chillmate.platform.Reply
import com.worxbend.chillmate.platform.ScriptedFetcher
import com.worxbend.chillmate.platform.domain.DeletePolicy
import com.worxbend.chillmate.platform.domain.DeleteResult
import com.worxbend.chillmate.platform.domain.HubId
import com.worxbend.chillmate.platform.domain.HubInsertError
import com.worxbend.chillmate.platform.domain.HubRecord
import com.worxbend.chillmate.platform.domain.IdempotencyClaim
import com.worxbend.chillmate.platform.domain.IdempotencyRequest
import com.worxbend.chillmate.platform.domain.IdempotencyWrite
import com.worxbend.chillmate.platform.domain.PageCursor
import com.worxbend.chillmate.platform.domain.ResourceId
import com.worxbend.chillmate.platform.domain.SampleQuery
import com.worxbend.chillmate.platform.domain.SampleRecord
import com.worxbend.chillmate.platform.domain.ScrapeCommit
import com.worxbend.chillmate.platform.domain.ScrapeKey
import com.worxbend.chillmate.platform.domain.ScrapeRecord
import com.worxbend.chillmate.platform.domain.SensorId
import com.worxbend.chillmate.platform.domain.SensorRecord
import com.worxbend.chillmate.platform.domain.SequenceIds
import com.worxbend.chillmate.platform.parse.PrometheusTextParser
import com.worxbend.chillmate.platform.store.MemoryReadingStore
import com.worxbend.chillmate.platform.store.ReadingStore

import java.time.Instant
import wvlet.uni.control.Control
import wvlet.uni.http.ContentType
import wvlet.uni.http.Request
import wvlet.uni.test.UniTest

class ProblemBodyTest extends UniTest:
  private def invalidArgument(detail: String): ProblemShape =
    ProblemShape(400, "INVALID_ARGUMENT", "invalid-argument", "Invalid argument", detail)

  test("negative page size") {
    val response = server().route(Request.get("http://127.0.0.1/v1/hubs?page_size=-1"))
    val body = ApiFixture.expectProblem(
      response,
      invalidArgument("page_size must be an integer greater than or equal to 0."),
    )
    assert(ApiFixture.stringField(ApiFixture.firstFieldError(body), "parameter") == "page_size")
  }

  test("rejected metrics url") {
    val response = server().route(
      Request
        .post("http://127.0.0.1/v1/hubs?hub_id=hall")
        .withJsonContent("""{"metrics_url":"http://example.com/other"}""")
    )
    val body = ApiFixture.expectProblem(
      response,
      invalidArgument("metrics_url must be an http URL with path /metrics and no userinfo."),
    )
    assert(ApiFixture.stringField(ApiFixture.firstFieldError(body), "pointer") == "#/metrics_url")
    assert(!response.contentAsString.getOrElse("").contains("example.com"))
  }

  test("missing resource") {
    val response = server().route(Request.get("http://127.0.0.1/v1/hubs/hall"))
    val body = ApiFixture.expectProblem(
      response,
      ProblemShape(404, "NOT_FOUND", "not-found", "Not found", "The resource does not exist."),
    )
    assert(body.get("errors").isEmpty)
  }

  test("method not allowed") {
    val response = server().route(Request.post("http://127.0.0.1/v1/hubs/hall"))
    val body = ApiFixture.expectProblem(
      response,
      ProblemShape(
        405,
        "METHOD_NOT_ALLOWED",
        "method-not-allowed",
        "Method not allowed",
        "This method is not allowed on this path.",
      ),
    )
    assert(body.get("errors").isEmpty)
    assert(response.header("Allow") == Some("GET, PATCH, DELETE"))
  }

  test("delete blocked by children") {
    val fetcher = new ScriptedFetcher(Reply.text(ApiFixture.TemperatureLine))
    Control.withResource(Loopback.open(fetcher)) { loop =>
      assert(ApiFixture.createHub(loop, "hall").statusCode == 201)
      assert(loop.send(Request.post(loop.url("/v1/hubs/hall:scrape"))).statusCode == 201)
      val response = loop.send(Request.delete(loop.url("/v1/hubs/hall")))
      val body = ApiFixture.expectProblem(
        response,
        ProblemShape(
          400,
          "FAILED_PRECONDITION",
          "failed-precondition",
          "Failed precondition",
          "The hub still has sensors, samples, or scrapes. Retry with force=true to delete them, or leave the hub.",
        ),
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
      ProblemShape(409, "ALREADY_EXISTS", "already-exists", "Already exists", "A hub with that hub_id already exists."),
    )
    assert(ApiFixture.stringField(ApiFixture.firstFieldError(body), "parameter") == "hub_id")
  }

  test("idempotency key still running") {
    val live = open()
    val request = create("hall").setHeader("Idempotency-Key", ApiFixture.IdempotencyKey)
    val fingerprint = ApiFixture.requestFingerprint(request)
    assert(
      live.store.claimIdempotency(IdempotencyRequest(ApiFixture.IdempotencyKey, fingerprint, ApiFixture.clock.instant())) ==
        IdempotencyClaim.Proceed
    )
    val response = live.server.route(request)
    ApiFixture.assertProblem(
      response,
      ProblemShape(
        409,
        "ABORTED",
        "aborted",
        "Request aborted",
        "A request with this Idempotency-Key is still running.",
      ),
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
      ProblemShape(
        422,
        "IDEMPOTENCY_KEY_REUSED",
        "idempotency-key-reused",
        "Idempotency key reused",
        "Idempotency-Key was reused with a different request.",
      ),
    )
    assert(ApiFixture.stringField(ApiFixture.firstFieldError(body), "parameter") == "Idempotency-Key")
  }

  test("payload too large") {
    val fat = "{\"metrics_url\":\"" + ("a" * 5000) + "\"}"
    val response = server().route(Request.post("http://127.0.0.1/v1/hubs?hub_id=hall").withJsonContent(fat))
    ApiFixture.expectProblem(
      response,
      ProblemShape(
        413,
        "PAYLOAD_TOO_LARGE",
        "payload-too-large",
        "Payload too large",
        "The request body must be at most 4096 bytes.",
      ),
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
      ProblemShape(
        415,
        "UNSUPPORTED_MEDIA_TYPE",
        "unsupported-media-type",
        "Unsupported media type",
        "Content-Type must be application/json.",
      ),
    )
  }

  test("internal") {
    val response = ApiFixture
      .platform(new BrokenStore, new SequenceIds, new PrometheusTextParser(), new QuietFetcher())
      .route(Request.get("http://127.0.0.1/v1/hubs"))
    ApiFixture.assertProblem(
      response,
      ProblemShape(
        500,
        "INTERNAL",
        "internal",
        "Internal error",
        "The service failed. Retry if the method is safe to retry.",
      ),
    )
    val raw = response.contentAsString.getOrElse("")
    assert(!raw.contains("store failed"))
    assert(!raw.contains("IllegalStateException"))
    assert(!raw.contains("BrokenStore"))
  }

  test("Problem instance correlates with echoed and regenerated X-Request-Id headers") {
    val srv = server()
    val notFound = ProblemShape(404, "NOT_FOUND", "not-found", "Not found", "The resource does not exist.")

    val echoedResp = srv.route(Request.get("http://127.0.0.1/v1/hubs/hall").setHeader("X-Request-Id", "req-echo-42"))
    assert(echoedResp.header("X-Request-Id") == Some("req-echo-42"))
    val echoedBody = ApiFixture.expectProblem(echoedResp, notFound)
    assert(ApiFixture.stringField(echoedBody, "instance") == "urn:chillmate:request:req-echo-42")

    val invalidResp = srv.route(Request.get("http://127.0.0.1/v1/hubs/hall").setHeader("X-Request-Id", "bad req id!"))
    val regenerated = invalidResp.header("X-Request-Id").getOrElse(fail("Missing regenerated X-Request-Id."))
    assert(regenerated != "bad req id!")
    val invalidBody = ApiFixture.expectProblem(invalidResp, notFound)
    assert(ApiFixture.stringField(invalidBody, "instance") == s"urn:chillmate:request:$regenerated")
    assert(!invalidResp.contentAsString.getOrElse("").contains("bad req id!"))
  }

  test("Problem JSON bodies never echo raw Idempotency-Key values") {
    val live = open()
    val malformedKey = "NOT-A-UUID-SECRET-TOKEN"
    val malformedResp = live.server.route(create("hall").setHeader("Idempotency-Key", malformedKey))
    ApiFixture.assertProblem(
      malformedResp,
      invalidArgument("Idempotency-Key must be a lowercase UUID."),
    )
    assert(!malformedResp.contentAsString.getOrElse("").contains(malformedKey))

    val inFlightKey = "123e4567-e89b-12d3-a456-426614174011"
    val inFlightReq = create("hall").setHeader("Idempotency-Key", inFlightKey)
    assert(
      live.store.claimIdempotency(
        IdempotencyRequest(inFlightKey, ApiFixture.requestFingerprint(inFlightReq), ApiFixture.clock.instant())
      ) == IdempotencyClaim.Proceed
    )
    val abortedResp = live.server.route(inFlightReq)
    ApiFixture.assertProblem(
      abortedResp,
      ProblemShape(
        409,
        "ABORTED",
        "aborted",
        "Request aborted",
        "A request with this Idempotency-Key is still running.",
      ),
    )
    assert(!abortedResp.contentAsString.getOrElse("").contains(inFlightKey))

    val reusedKey = "123e4567-e89b-12d3-a456-426614174022"
    assert(live.server.route(create("attic").setHeader("Idempotency-Key", reusedKey)).statusCode == 201)
    val reusedResp = live.server.route(create("cellar").setHeader("Idempotency-Key", reusedKey))
    ApiFixture.assertProblem(
      reusedResp,
      ProblemShape(
        422,
        "IDEMPOTENCY_KEY_REUSED",
        "idempotency-key-reused",
        "Idempotency key reused",
        "Idempotency-Key was reused with a different request.",
      ),
    )
    assert(!reusedResp.contentAsString.getOrElse("").contains(reusedKey))
  }

  test("FieldError enforces non-empty detail/code and exactly one non-empty pointer or parameter") {
    val byPointer = FieldError.forPointer("bad url", "#/metrics_url", ProblemKind.InvalidArgument)
    assert(byPointer == FieldError("bad url", Some("#/metrics_url"), None, "INVALID_ARGUMENT"))
    val byParam = FieldError.forParameter("bad id", "hub_id", ProblemKind.AlreadyExists)
    assert(byParam == FieldError("bad id", None, Some("hub_id"), "ALREADY_EXISTS"))

    val pointer = Some("#/a")
    val parameter = Some("param")
    val emptyValue = Some("")
    val _ = intercept[IllegalArgumentException](FieldError("", pointer, None, "INVALID_ARGUMENT"))
    val _ = intercept[IllegalArgumentException](FieldError("detail", pointer, None, ""))
    val _ = intercept[IllegalArgumentException](FieldError("detail", None, None, "INVALID_ARGUMENT"))
    val _ = intercept[IllegalArgumentException](FieldError("detail", pointer, parameter, "INVALID_ARGUMENT"))
    val _ = intercept[IllegalArgumentException](FieldError("detail", emptyValue, None, "INVALID_ARGUMENT"))
    val _ = intercept[IllegalArgumentException](FieldError("detail", None, emptyValue, "INVALID_ARGUMENT"))
    val _ = intercept[IllegalArgumentException](FieldError.forPointer("detail", "", ProblemKind.InvalidArgument))
    val _ = intercept[IllegalArgumentException](FieldError.forParameter("detail", "", ProblemKind.InvalidArgument))
  }

  test("ContentTypes.mediaType and Problems.isProblem enforce RFC 9110 exact media-type matching") {
    assert(ContentTypes.mediaType("application/problem+json") == "application/problem+json")
    assert(ContentTypes.mediaType("APPLICATION/PROBLEM+JSON; charset=utf-8") == "application/problem+json")
    assert(ContentTypes.mediaType("  Application/Problem+JSON ; charset=utf-8 ") == "application/problem+json")
    assert(ContentTypes.mediaType("application/problem+json-extra") == "application/problem+json-extra")

    assert(Problems.isProblem(wvlet.uni.http.Response.ok.setHeader("Content-Type", "APPLICATION/PROBLEM+JSON; charset=utf-8")))
    assert(Problems.isProblem(wvlet.uni.http.Response.ok.setHeader("Content-Type", " application/problem+json ; lang=en ")))
    assert(!Problems.isProblem(wvlet.uni.http.Response.ok.setHeader("Content-Type", "application/problem+json-extra")))
    assert(!Problems.isProblem(wvlet.uni.http.Response.ok.setHeader("Content-Type", "application/problem+json2; charset=utf-8")))
  }

  test("Problems.invalidParameter and invalidPointer emit exact RFC 9457 error objects") {
    val paramResp = Problems.invalidParameter("req-p", "hub_id", "hub_id is required.")
    val paramBody = ApiFixture.expectProblem(paramResp, invalidArgument("hub_id is required."), requireNoStore = false)
    val paramErr = ApiFixture.firstFieldError(paramBody)
    assert(ApiFixture.stringField(paramErr, "parameter") == "hub_id")
    assert(ApiFixture.stringField(paramErr, "detail") == "hub_id is required.")
    assert(ApiFixture.stringField(paramErr, "code") == "INVALID_ARGUMENT")

    val ptrResp = Problems.invalidPointer("req-ptr", "#/metrics_url", "metrics_url is required.")
    val ptrBody = ApiFixture.expectProblem(ptrResp, invalidArgument("metrics_url is required."), requireNoStore = false)
    val ptrErr = ApiFixture.firstFieldError(ptrBody)
    assert(ApiFixture.stringField(ptrErr, "pointer") == "#/metrics_url")
    assert(ApiFixture.stringField(ptrErr, "detail") == "metrics_url is required.")
    assert(ApiFixture.stringField(ptrErr, "code") == "INVALID_ARGUMENT")
  }

  private def server(): PlatformServer = open().server

  private def open(): Live =
    val ids = new SequenceIds
    val store = new MemoryReadingStore(ids)
    Live(ApiFixture.platform(store, ids, new PrometheusTextParser(), new QuietFetcher()), store)

  private def create(id: String): Request =
    ApiFixture.createHubRequest("http://127.0.0.1", id)

private final case class Live(server: PlatformServer, store: MemoryReadingStore)

private final class BrokenStore extends ReadingStore:
  def listHubs(after: Option[HubId], limit: Int): Vector[HubRecord] =
    throw new IllegalStateException("store failed")

  def insertHub(hub: HubRecord, record: Option[HubRecord => IdempotencyWrite]): Either[HubInsertError, HubRecord] =
    unused
  def findHub(id: HubId): Option[HubRecord] = unused
  def updateMetricsUrl(id: HubId, metricsUrl: String, updateTime: Instant): Option[HubRecord] = unused
  def deleteHub(id: HubId, policy: DeletePolicy): DeleteResult = unused
  def findSensor(hubId: HubId, sensorId: SensorId): Option[SensorRecord] = unused
  def listSensors(hubId: HubId, after: Option[SensorId], limit: Int): Vector[SensorRecord] = unused
  def latestSamples(hubId: HubId, sensorId: SensorId): Vector[SampleRecord] = unused
  def findSample(hubId: HubId, sensorId: SensorId, sampleId: ResourceId): Option[SampleRecord] = unused
  def listSamples(query: SampleQuery): Vector[SampleRecord] = unused
  def findScrape(hubId: HubId, scrapeId: ResourceId): Option[ScrapeRecord] = unused
  def listScrapes(hubId: HubId, after: Option[ScrapeKey], limit: Int): Vector[ScrapeRecord] = unused
  def commitScrape(commit: ScrapeCommit, record: Option[ScrapeRecord => IdempotencyWrite]): ScrapeRecord = unused
  def claimIdempotency(request: IdempotencyRequest): IdempotencyClaim = unused
  def abandonIdempotency(key: String): Unit = ()
  def completeIdempotency(write: IdempotencyWrite): Unit = ()
  def putCursor(token: String, cursor: PageCursor, createdAt: Instant): Unit = ()
  def findCursor(token: String): Option[PageCursor] = unused

  private def unused: Nothing = throw new UnsupportedOperationException("unused")
