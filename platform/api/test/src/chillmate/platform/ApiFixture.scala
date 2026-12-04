package chillmate.platform

import chillmate.platform.domain.HubRecord
import chillmate.platform.domain.IdSource
import chillmate.platform.domain.SequenceIds
import chillmate.platform.http.PlatformServer
import chillmate.platform.parse.PrometheusTextParser
import chillmate.platform.scrape.FetchAttempt
import chillmate.platform.scrape.MetricsFetcher
import chillmate.platform.scrape.ScrapeConfig
import chillmate.platform.store.MemoryReadingStore
import chillmate.platform.store.ReadingStore

import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import wvlet.uni.http.Http
import wvlet.uni.http.HttpException
import wvlet.uni.http.HttpMaxRetryException
import wvlet.uni.http.HttpServer
import wvlet.uni.http.HttpSyncClient
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.json.JSON
import wvlet.uni.rx.Rx
import wvlet.uni.test.*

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

  def clock: Clock = Clock.fixed(When, ZoneOffset.UTC)

  def store(): MemoryReadingStore = new MemoryReadingStore(new SequenceIds)

  def hub(id: String): HubRecord = HubRecord(id, MetricsUrl, When, When)

  def call(client: HttpSyncClient, request: Request): Response =
    try client.send(request)
    catch
      case error: HttpException =>
        error.response match
          case Some(response) => response
          case None           => throw error
      case error: HttpMaxRetryException => error.response

  def listen(handler: Request => Response): HttpServer =
    val server = Http.server.withPort(0).withRxHandler(request => Rx.single(handler(request))).start()
    val latch = new CountDownLatch(1)
    server.whenReady.run(_ => latch.countDown())
    if !latch.await(10, TimeUnit.SECONDS) then
      server.stop()
      throw IllegalStateException("The upstream server did not bind.")
    server

  def bytes(text: String): Array[Byte] = text.getBytes(java.nio.charset.StandardCharsets.UTF_8)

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

  def expectProblem(
      response: Response,
      status: Int,
      code: String,
      typeSuffix: String,
      title: String,
      detail: String
  ): JSON.JSONObject =
    assert(response.statusCode == status)
    assert(response.header("Cache-Control") == Some("no-store"))
    response.header("Content-Type") match
      case Some(value) if value.startsWith("application/problem+json") => ()
      case other => throw IllegalStateException(s"Content-Type was $other.")
    val body = json(response)
    assert(stringField(body, "code") == code)
    assert(stringField(body, "type") == s"tag:chillmate,2026-12-02:$typeSuffix")
    assert(stringField(body, "title") == title)
    assert(stringField(body, "detail") == detail)
    assert(longField(body, "status") == status.toLong)
    assert(stringField(body, "instance").startsWith("urn:chillmate:request:"))
    body

final class Loopback(
    val server: PlatformServer,
    val client: HttpSyncClient,
    val store: ReadingStore
) extends AutoCloseable:
  def port: Int = server.localPort

  def url(path: String): String = s"http://127.0.0.1:$port$path"

  def send(request: Request): Response = ApiFixture.call(client, request)

  def close(): Unit =
    client.close()
    server.close()

object Loopback:
  def open(
      store: ReadingStore,
      fetcher: MetricsFetcher,
      clock: Clock,
      ids: IdSource
  ): Loopback =
    val server = new PlatformServer(ScrapeConfig(0), clock, ids, store, new PrometheusTextParser(), fetcher)
    server.start()
    val client = Http.client.noRetry.newSyncClient
    new Loopback(server, client, store)

  def open(fetcher: MetricsFetcher): Loopback =
    val ids = new SequenceIds
    open(new MemoryReadingStore(ids), fetcher, ApiFixture.clock, ids)

final class ScriptedFetcher(steps: FetchAttempt*) extends MetricsFetcher:
  private val pending = scala.collection.mutable.Queue.from(steps)

  def fetch(url: String): FetchAttempt =
    if pending.isEmpty then FetchAttempt.Unreachable
    else pending.dequeue()

final class QuietFetcher extends MetricsFetcher:
  def fetch(url: String): FetchAttempt = FetchAttempt.Unreachable
