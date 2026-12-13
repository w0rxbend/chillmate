package com.worxbend.chillmate.platform

import com.worxbend.chillmate.platform.config.ServerConfig
import com.worxbend.chillmate.platform.domain.HubId
import com.worxbend.chillmate.platform.domain.HubRecord
import com.worxbend.chillmate.platform.domain.IdSource
import com.worxbend.chillmate.platform.domain.RequestFingerprint
import com.worxbend.chillmate.platform.domain.SequenceIds
import com.worxbend.chillmate.platform.http.PlatformServer
import com.worxbend.chillmate.platform.parse.ExpositionParser
import com.worxbend.chillmate.platform.parse.PrometheusTextParser
import com.worxbend.chillmate.platform.scrape.HubFetchGate
import com.worxbend.chillmate.platform.scrape.HubGate
import com.worxbend.chillmate.platform.scrape.LatestExposition
import com.worxbend.chillmate.platform.scrape.MetricsFetcher
import com.worxbend.chillmate.platform.scrape.ReadBody
import com.worxbend.chillmate.platform.scrape.RetriableHubError
import com.worxbend.chillmate.platform.scrape.ScrapeService
import com.worxbend.chillmate.platform.store.MemoryReadingStore
import com.worxbend.chillmate.platform.store.ReadingStore

import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import scala.util.control.NonFatal
import wvlet.uni.control.RateLimiter
import wvlet.uni.http.Http
import wvlet.uni.http.HttpException
import wvlet.uni.http.HttpMaxRetryException
import wvlet.uni.http.HttpServer
import wvlet.uni.http.HttpSyncClient
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.json.JSON
import wvlet.uni.rx.OnCompletion
import wvlet.uni.rx.OnFailure
import wvlet.uni.rx.OnNext
import wvlet.uni.rx.Rx
import wvlet.uni.rx.RxRunner

/** The fields every problem body must carry, written out as literals so the oracle stays independent. */
final case class ProblemShape(status: Int, code: String, typeSuffix: String, title: String, detail: String)

object ApiFixture:
  val LivingRoom: String =
    """# HELP mijia_temperature_celsius Last reported temperature.
      |# TYPE mijia_temperature_celsius gauge
      |mijia_temperature_celsius{name="living-room",mac="A4:C1:38:02:83:F4"} 23.4
      |# HELP mijia_humidity_percent Last reported relative humidity.
      |# TYPE mijia_humidity_percent gauge
      |mijia_humidity_percent{name="living-room",mac="A4:C1:38:02:83:F4"} 46.7
      |# HELP mijia_battery_percent Last reported battery level.
      |# TYPE mijia_battery_percent gauge
      |mijia_battery_percent{name="living-room",mac="A4:C1:38:02:83:F4"} 87
      |# HELP mijia_weight_kilograms Last reported body weight.
      |# TYPE mijia_weight_kilograms gauge
      |mijia_weight_kilograms{name="living-room",mac="A4:C1:38:02:83:F4"} 71.5
      |# HELP mijia_rssi_dbm Signal strength of the last advertisement.
      |# TYPE mijia_rssi_dbm gauge
      |mijia_rssi_dbm{name="living-room",mac="A4:C1:38:02:83:F4"} -70
      |# HELP mijia_reading_age_seconds Seconds since the last valid frame.
      |# TYPE mijia_reading_age_seconds gauge
      |mijia_reading_age_seconds{name="living-room",mac="A4:C1:38:02:83:F4"} 12
      |""".stripMargin

  val HelpOnly: String =
    """# HELP mijia_temperature_celsius Last reported temperature.
      |# TYPE mijia_temperature_celsius gauge
      |# HELP mijia_humidity_percent Last reported relative humidity.
      |# TYPE mijia_humidity_percent gauge
      |# HELP mijia_battery_percent Last reported battery level.
      |# TYPE mijia_battery_percent gauge
      |# HELP mijia_weight_kilograms Last reported body weight.
      |# TYPE mijia_weight_kilograms gauge
      |# HELP mijia_rssi_dbm Signal strength of the last advertisement.
      |# TYPE mijia_rssi_dbm gauge
      |# HELP mijia_reading_age_seconds Seconds since the last valid frame.
      |# TYPE mijia_reading_age_seconds gauge
      |""".stripMargin

  val TemperatureLine: String =
    "mijia_temperature_celsius{name=\"living-room\",mac=\"A4:C1:38:02:83:F4\"} 23.4\n"

  val MetricsUrl: String = "http://127.0.0.1/metrics"
  val When: Instant = Instant.parse("2026-12-02T15:00:00Z")

  val BindTimeoutSeconds: Long = 10L

  def clock: Clock = Clock.fixed(When, ZoneOffset.UTC)

  def store(): MemoryReadingStore = new MemoryReadingStore(new SequenceIds)

  def hub(id: String): HubRecord = HubRecord(HubId.trusted(id), MetricsUrl, When, When)

  /** Production breaker and retry count, but no rate limit and no backoff wait, so tests do not sleep. */
  def openGate(read: String => ReadBody): HubFetchGate =
    val retry = RetriableHubError.policy(HubFetchGate.RetryLimit, 0, 1)
    val unlimited = (hubId: String) => HubGate(HubFetchGate.breakerFor(hubId), RateLimiter.unlimited)
    HubFetchGate(HubFetchGate.newGates(), unlimited, retry, read)

  def platform(store: ReadingStore, ids: IdSource, parser: ExpositionParser, fetcher: MetricsFetcher): PlatformServer =
    platform(store, ids, parser, fetcher, clock)

  def platform(
      store: ReadingStore,
      ids: IdSource,
      parser: ExpositionParser,
      fetcher: MetricsFetcher,
      activeClock: Clock,
  ): PlatformServer =
    val scrapes = new ScrapeService(openGate(fetcher.fetch), LatestExposition.open, parser, store, activeClock, ids)
    new PlatformServer(ServerConfig(0), activeClock, ids, store, scrapes)

  def requestFingerprint(request: Request): RequestFingerprint =
    val digest = MessageDigest.getInstance("SHA-256").digest(request.content.toContentBytes)
    RequestFingerprint(request.method.name, normalizedPath(request.path), request.query.getOrElse(""), digest)

  private def normalizedPath(raw: String): String =
    val stripped =
      if raw.regionMatches(true, 0, "http://", 0, 7) || raw.regionMatches(true, 0, "https://", 0, 8) then
        val rest = raw.substring(raw.indexOf("://") + 3)
        val delim = rest.indexWhere(ch => ch == '/' || ch == '?' || ch == '#')
        if delim >= 0 && rest.charAt(delim) == '/' then
          val end = rest.indexWhere(ch => ch == '?' || ch == '#', delim + 1)
          if end < 0 then rest.substring(delim) else rest.substring(delim, end)
        else "/"
      else raw
    stripped.replace("%3A", ":").replace("%3a", ":")

  def call(client: HttpSyncClient, request: Request): Response =
    try client.send(request)
    catch
      case error: HttpException =>
        error.response match
          case Some(response) => response
          case None           => throw error
      case error: HttpMaxRetryException => error.response

  def listen(handler: Request => Response): HttpServer =
    val server = Http.server
      .withHost(PlatformServer.LoopbackHost)
      .withPort(0)
      .withRxHandler(request => Rx.single(handler(request)))
      .start()
    try
      awaitReady(server)
      server
    catch
      case primary: Throwable =>
        try server.stop()
        catch case NonFatal(secondary) => if secondary ne primary then primary.addSuppressed(secondary)
        throw primary

  private def awaitReady(server: HttpServer): Unit =
    val latch = new CountDownLatch(1)
    val bindFailure = new AtomicReference[Option[Throwable]](None)
    val ready = RxRunner.runOnce(server.whenReady) {
      case OnNext(_) => latch.countDown()
      case OnFailure(err) =>
        val _ = bindFailure.compareAndSet(None, Some(err))
        latch.countDown()
      case OnCompletion => ()
    }
    try
      if !latch.await(BindTimeoutSeconds, TimeUnit.SECONDS) then
        throw IllegalStateException("The upstream server did not bind.")
      bindFailure.get().foreach(throw _)
    catch
      case primary: Throwable =>
        try ready.cancel
        catch case NonFatal(secondary) => if secondary ne primary then primary.addSuppressed(secondary)
        throw primary
    ready.cancel

  def bytes(text: String): Array[Byte] = text.getBytes(StandardCharsets.UTF_8)

  def json(response: Response): JSON.JSONObject =
    response.contentAsString match
      case Some(text) =>
        JSON.parse(text) match
          case obj: JSON.JSONObject => obj
          case _                    => throw IllegalStateException("The response is not a JSON object.")
      case None => throw IllegalStateException("The response has no body.")

  def stringField(obj: JSON.JSONObject, name: String): String =
    obj.get(name) match
      case Some(JSON.JSONString(value)) => value
      case _                             => throw IllegalStateException(s"Missing string $name.")

  def longField(obj: JSON.JSONObject, name: String): Long =
    obj.get(name) match
      case Some(JSON.JSONLong(value)) => value
      case _                          => throw IllegalStateException(s"Missing long $name.")

  def arrayField(obj: JSON.JSONObject, name: String): Seq[JSON.JSONValue] =
    obj.get(name) match
      case Some(JSON.JSONArray(values)) => values
      case _                            => throw IllegalStateException(s"Missing array $name.")

  val IdempotencyKey: String = "123e4567-e89b-12d3-a456-426614174000"

  def jsonBody(url: String, body: String): Request =
    Request.post(url).withJsonContent(body)

  def createHubRequest(
      baseUrl: String,
      id: String,
      metricsUrl: String = MetricsUrl,
      idempotencyKey: Option[String] = None,
  ): Request =
    val request = Request
      .post(s"$baseUrl/v1/hubs?hub_id=$id")
      .withJsonContent(s"""{"metrics_url":"$metricsUrl"}""")
    idempotencyKey.fold(request)(key => request.setHeader("Idempotency-Key", key))

  def createHub(
      loop: Loopback,
      id: String,
      metricsUrl: String = MetricsUrl,
      idempotencyKey: Option[String] = None,
  ): Response =
    loop.send(createHubRequest(s"http://127.0.0.1:${loop.port}", id, metricsUrl, idempotencyKey))

  def firstFieldError(body: JSON.JSONObject): JSON.JSONObject =
    arrayField(body, "errors").head match
      case obj: JSON.JSONObject => obj
      case _                    => throw IllegalStateException("The error entry is not an object.")

  def expectProblem(
      response: Response,
      expected: ProblemShape,
      requireNoStore: Boolean = true,
      matchRequestId: Boolean = true,
  ): JSON.JSONObject =
    assert(response.statusCode == expected.status)
    if requireNoStore then assert(response.header("Cache-Control") == Some("no-store"))
    response.header("Content-Type") match
      case Some(value) if value.startsWith("application/problem+json") => ()
      case other => throw IllegalStateException(s"Content-Type was $other.")
    val body = json(response)
    assert(stringField(body, "code") == expected.code)
    assert(stringField(body, "type") == s"tag:chillmate,2026-12-02:${expected.typeSuffix}")
    assert(stringField(body, "title") == expected.title)
    assert(stringField(body, "detail") == expected.detail)
    assert(longField(body, "status") == expected.status.toLong)
    val instance = stringField(body, "instance")
    if matchRequestId then
      response.header("X-Request-Id") match
        case Some(reqId) => assert(instance == s"urn:chillmate:request:$reqId")
        case None        => assert(instance.startsWith("urn:chillmate:request:"))
    else assert(instance.startsWith("urn:chillmate:request:"))
    body

  def assertProblem(
      response: Response,
      expected: ProblemShape,
      requireNoStore: Boolean = true,
      matchRequestId: Boolean = true,
  ): Unit =
    val _ = expectProblem(response, expected, requireNoStore, matchRequestId)

/** Scripted hub answers. Left is a transport failure, which the gate retries. */
object Reply:
  def text(body: String): Either[IOException, ReadBody] = Right(ReadBody.Text(body))

  def status(code: Int): Either[IOException, ReadBody] = Right(ReadBody.Status(code))

  def unreachable: Either[IOException, ReadBody] = Left(new IOException("The hub could not be reached."))

final class Loopback(
    val server: PlatformServer,
    val client: HttpSyncClient,
    val store: ReadingStore,
) extends AutoCloseable:
  def port: Int = server.localPort

  def url(path: String): String = s"http://127.0.0.1:$port$path"

  def send(request: Request): Response = ApiFixture.call(client, request)

  def close(): Unit =
    var primary: Throwable | Null = null
    try client.close()
    catch
      case NonFatal(error) =>
        primary = error
        throw error
    finally
      try server.close()
      catch
        case NonFatal(error) =>
          if primary != null then primary.addSuppressed(error)
          else throw error

object Loopback:
  def open(store: ReadingStore, ids: IdSource, fetcher: MetricsFetcher): Loopback =
    val server = ApiFixture.platform(store, ids, new PrometheusTextParser(), fetcher)
    server.start()
    var opened = false
    try
      val client = Http.client.noRetry.newSyncClient
      opened = true
      new Loopback(server, client, store)
    finally
      if !opened then server.close()

  def open(fetcher: MetricsFetcher): Loopback =
    val ids = new SequenceIds
    open(new MemoryReadingStore(ids), ids, fetcher)

/** Answers each fetch with the next step. Once the steps run out, the hub is unreachable. */
final class ScriptedFetcher(steps: Either[IOException, ReadBody]*) extends MetricsFetcher:
  private val pending = new ConcurrentLinkedQueue[Either[IOException, ReadBody]](java.util.List.of(steps*))

  def fetch(url: String): ReadBody =
    Option(pending.poll()).getOrElse(Reply.unreachable).fold(failure => throw failure, identity)

final class QuietFetcher extends MetricsFetcher:
  def fetch(url: String): ReadBody = throw new IOException("The hub could not be reached.")

/** Deterministic UTC clock whose instant can be stepped forward by tests. */
final class MutableClock(initial: Instant = ApiFixture.When) extends Clock:
  private val current = new AtomicReference[Instant](initial)

  override def getZone: ZoneId = ZoneOffset.UTC

  override def withZone(zone: ZoneId): Clock = this

  override def instant(): Instant = current.get()

  def set(instant: Instant): Unit = current.set(instant)

  def advance(duration: Duration): Unit =
    val _ = current.updateAndGet(_.plus(duration))
