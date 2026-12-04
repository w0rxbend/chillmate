package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.config.ServerConfig
import com.worxbend.chillmate.platform.domain.DeleteResult
import com.worxbend.chillmate.platform.domain.HubId
import com.worxbend.chillmate.platform.domain.HubInsertError
import com.worxbend.chillmate.platform.domain.HubRecord
import com.worxbend.chillmate.platform.domain.IdPattern
import com.worxbend.chillmate.platform.domain.IdSource
import com.worxbend.chillmate.platform.domain.ResourceId
import com.worxbend.chillmate.platform.domain.SampleQuery
import com.worxbend.chillmate.platform.domain.ScrapeRecord
import com.worxbend.chillmate.platform.domain.SensorId
import com.worxbend.chillmate.platform.scrape.ScrapeAttempt
import com.worxbend.chillmate.platform.scrape.ScrapeService
import com.worxbend.chillmate.platform.store.ReadingStore

import java.time.Clock
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import scala.util.control.NonFatal
import wvlet.uni.http.Http
import wvlet.uni.http.HttpMethod
import wvlet.uni.http.HttpServer
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.log.LogSupport
import wvlet.uni.rx.Rx

/** The HTTP API: server lifecycle, routing, and one handler per method and path. */
final class PlatformServer(
    config: ServerConfig,
    clock: Clock,
    ids: IdSource,
    store: ReadingStore,
    scrapes: ScrapeService,
) extends AutoCloseable,
      LogSupport:
  private val current = new AtomicReference[Option[HttpServer]](None)
  private val gate = new Object
  private val paging = new Paging(store, ids, clock)
  private val idempotency = new Idempotency(store, clock)

  def start(): Unit =
    gate.synchronized {
      if current.get.isEmpty then
        val server = Http.server
          .withPort(config.listenPort)
          .withRxHandler(request => Rx.single(route(request)))
          .start()
        awaitReady(server)
        current.set(Some(server))
    }

  def localPort: Int =
    current.get match
      case Some(server) => server.localPort
      case None         => throw IllegalStateException("The server is not started.")

  def close(): Unit =
    current.getAndSet(None).foreach(_.stop())

  def route(request: Request): Response =
    val requestId = requestIdOf(request)
    try
      val outcome = dispatch(request, requestId)
      stamp(outcome.response, requestId, cacheOf(outcome))
    catch
      case NonFatal(failure) =>
        error(s"Request $requestId failed.", failure)
        stamp(Problems.internal(requestId), requestId, PlatformServer.NoStore)

  private def dispatch(request: Request, requestId: String): Outcome =
    Route.of(request.path) match
      case None => Outcome(None, Problems.notFound(requestId))
      case Some(route) if !route.isAllowed(request.method) =>
        Outcome(Some(route), Problems.methodNotAllowed(requestId, route.allow))
      case Some(route) =>
        route.target match
          case Left(name)    => Outcome(Some(route), badPathId(name, requestId))
          case Right(target) => Outcome(Some(route), handle(target, request, requestId))

  private def handle(target: Target, request: Request, requestId: String): Response =
    target match
      case Target.Hubs =>
        request.method match
          case HttpMethod.GET  => listHubs(request, requestId)
          case HttpMethod.POST => createHub(request, requestId)
          case _               => Problems.methodNotAllowed(requestId, Route.Hubs.allow)
      case Target.Hub(id) =>
        request.method match
          case HttpMethod.GET    => getHub(id, requestId)
          case HttpMethod.PATCH  => patchHub(id, request, requestId)
          case HttpMethod.DELETE => deleteHub(id, request, requestId)
          case _                 => Problems.methodNotAllowed(requestId, Route.Hub(id.value).allow)
      case Target.Scrape(id)                  => scrapeHub(id, request, requestId)
      case Target.Sensors(hub)                => listSensors(hub, request, requestId)
      case Target.Sensor(hub, sensor)         => getSensor(hub, sensor, requestId)
      case Target.Samples(hub, sensor)        => listSamples(hub, sensor, request, requestId)
      case Target.Sample(hub, sensor, sample) => getSample(hub, sensor, sample, requestId)
      case Target.Scrapes(hub)                => listScrapes(hub, request, requestId)
      case Target.OneScrape(hub, scrape)      => getScrape(hub, scrape, requestId)

  private def listHubs(request: Request, requestId: String): Response =
    val listed = for
      query <- QueryParams.read(request, Paging.Params, requestId)
      page <- Paging.pageRequest(query, requestId)
      after <- paging.resolveCursor(page.token, Paging.hubs, requestId)
    yield
      val rows = store.listHubs(after.map(HubId.trusted), page.size + 1)
      paging.pageOf(rows, page.size, Paging.hubs)(_.id.value, WireJson.hub)
    listed.merge

  private def createHub(request: Request, requestId: String): Response =
    idempotency.withKey(request, requestId) { key =>
      val created = for
        query <- QueryParams.read(request, Set("hub_id"), requestId)
        id <- RequestArguments.hubId(query.get("hub_id"), requestId)
        fields <- JsonBodyReader.jsonObject(request, requestId)
        _ <- JsonBodyReader.rejectUnknown(fields, Set("metrics_url"), requestId)
        url <- RequestArguments.requiredMetricsUrl(fields, requestId)
        saved <- insertHub(id, url, key, requestId)
      yield createdHub(saved)
      created.left.map(problem => idempotency.remember(key, problem)).merge
    }

  /** The key is completed in the same transaction as the insert. */
  private def insertHub(id: HubId, url: String, key: Option[String], requestId: String): Either[Response, HubRecord] =
    val now = clock.instant()
    val writer = key.map(value => (saved: HubRecord) => idempotency.write(value, createdHub(saved)))
    store.insertHub(HubRecord(id, url, now, now), writer).left.map { case HubInsertError.AlreadyExists =>
      Problems.alreadyExists(requestId)
    }

  private def getHub(id: HubId, requestId: String): Response =
    store.findHub(id) match
      case Some(hub) => Response.ok.withJsonContent(WireJson.hub(hub))
      case None      => Problems.notFound(requestId)

  private def patchHub(id: HubId, request: Request, requestId: String): Response =
    val patched = for
      query <- QueryParams.read(request, Set("update_mask"), requestId)
      fields <- JsonBodyReader.jsonObject(request, requestId)
      _ <- JsonBodyReader.rejectUnknown(fields, Set("metrics_url"), requestId)
      url <- RequestArguments.maskedMetricsUrl(query.get("update_mask"), fields, requestId)
      hub <- applyPatch(id, url).toRight(Problems.notFound(requestId))
    yield Response.ok.withJsonContent(WireJson.hub(hub))
    patched.merge

  private def applyPatch(id: HubId, url: Option[String]): Option[HubRecord] =
    url match
      case None        => store.findHub(id)
      case Some(value) => store.updateMetricsUrl(id, value, clock.instant())

  private def deleteHub(id: HubId, request: Request, requestId: String): Response =
    val deleted = for
      query <- QueryParams.read(request, Set("force"), requestId)
      policy <- RequestArguments.deletePolicy(query.get("force"), requestId)
    yield deleteResponse(store.deleteHub(id, policy), requestId)
    deleted.merge

  private def deleteResponse(result: DeleteResult, requestId: String): Response =
    result match
      case DeleteResult.Missing => Problems.notFound(requestId)
      case DeleteResult.Blocked => Problems.failedPrecondition(requestId)
      case DeleteResult.Deleted => Response.noContent

  private def scrapeHub(id: HubId, request: Request, requestId: String): Response =
    store.findHub(id) match
      case None => Problems.notFound(requestId)
      case Some(hub) =>
        idempotency.withKey(request, requestId) { key =>
          val scraped = for
            _ <- QueryParams.read(request, Set.empty, requestId)
            _ <- RequestArguments.emptyScrapeBody(request, requestId)
            saved <- storeScrape(hub, key, requestId)
          yield createdScrape(hub.id, saved)
          scraped.left.map(problem => idempotency.remember(key, problem)).merge
        }

  /** A stored scrape completes the key in the same transaction. */
  private def storeScrape(hub: HubRecord, key: Option[String], requestId: String): Either[Response, ScrapeRecord] =
    val writer = key.map(value => (saved: ScrapeRecord) => idempotency.write(value, createdScrape(hub.id, saved)))
    scrapes.scrape(hub, writer) match
      case ScrapeAttempt.Stored(saved) => Right(saved)
      case ScrapeAttempt.Shed          => Left(Problems.shed(requestId))
      case ScrapeAttempt.Open          => Left(Problems.paused(requestId))

  private def listSensors(hub: HubId, request: Request, requestId: String): Response =
    val listing = Paging.sensors(hub)
    val listed = for
      _ <- requireHub(hub, requestId)
      query <- QueryParams.read(request, Paging.Params, requestId)
      page <- Paging.pageRequest(query, requestId)
      after <- paging.resolveCursor(page.token, listing, requestId)
    yield
      val rows = store.listSensors(hub, after.map(SensorId.trusted), page.size + 1)
      paging.pageOf(rows, page.size, listing)(
        _.sensorId.value,
        sensor => WireJson.sensor(sensor, store.latestSamples(hub, sensor.sensorId)),
      )
    listed.merge

  private def getSensor(hub: HubId, sensor: SensorId, requestId: String): Response =
    val found = for
      _ <- requireHub(hub, requestId)
      record <- store.findSensor(hub, sensor).toRight(Problems.notFound(requestId))
    yield Response.ok.withJsonContent(WireJson.sensor(record, store.latestSamples(hub, sensor)))
    found.merge

  private def listSamples(hub: HubId, sensor: SensorId, request: Request, requestId: String): Response =
    val listed = for
      _ <- requireSensor(hub, sensor, requestId)
      query <- QueryParams.read(request, RequestArguments.SampleParams, requestId)
      page <- Paging.pageRequest(query, requestId)
      window <- RequestArguments.sampleWindow(query, requestId)
      response <- samplePage(SampleQuery(hub, sensor, window, None, page.size + 1), page, requestId)
    yield response
    listed.merge

  private def samplePage(query: SampleQuery, page: PageRequest, requestId: String): Either[Response, Response] =
    val listing = Paging.samples(query)
    for
      rawKey <- paging.resolveCursor(page.token, listing, requestId)
      after <- Paging.sampleKey(rawKey, requestId)
    yield
      val rows = store.listSamples(query.copy(after = after))
      paging.pageOf(rows, page.size, listing)(Paging.sampleSortKey, WireJson.sample)

  private def getSample(hub: HubId, sensor: SensorId, sample: ResourceId, requestId: String): Response =
    val found = for
      _ <- requireSensor(hub, sensor, requestId)
      record <- store.findSample(hub, sensor, sample).toRight(Problems.notFound(requestId))
    yield Response.ok.withJsonContent(WireJson.sample(record))
    found.merge

  private def listScrapes(hub: HubId, request: Request, requestId: String): Response =
    val listing = Paging.scrapes(hub)
    val listed = for
      _ <- requireHub(hub, requestId)
      query <- QueryParams.read(request, Paging.Params, requestId)
      page <- Paging.pageRequest(query, requestId)
      rawKey <- paging.resolveCursor(page.token, listing, requestId)
      after <- Paging.scrapeKey(rawKey, requestId)
    yield
      val rows = store.listScrapes(hub, after, page.size + 1)
      paging.pageOf(rows, page.size, listing)(Paging.scrapeSortKey, WireJson.scrape)
    listed.merge

  private def getScrape(hub: HubId, scrape: ResourceId, requestId: String): Response =
    val found = for
      _ <- requireHub(hub, requestId)
      record <- store.findScrape(hub, scrape).toRight(Problems.notFound(requestId))
    yield Response.ok.withJsonContent(WireJson.scrape(record))
    found.merge

  private def createdHub(hub: HubRecord): Response =
    Response.created.withJsonContent(WireJson.hub(hub)).withLocation(s"/v1/hubs/${hub.id.value}")

  private def createdScrape(hub: HubId, scrape: ScrapeRecord): Response =
    Response.created
      .withJsonContent(WireJson.scrape(scrape))
      .withLocation(s"/v1/hubs/${hub.value}/scrapes/${scrape.scrapeId.value}")

  private def requireHub(id: HubId, requestId: String): Either[Response, Unit] =
    if store.findHub(id).isEmpty then Left(Problems.notFound(requestId)) else Right(())

  private def requireSensor(hub: HubId, sensor: SensorId, requestId: String): Either[Response, Unit] =
    requireHub(hub, requestId).flatMap { _ =>
      if store.findSensor(hub, sensor).isEmpty then Left(Problems.notFound(requestId)) else Right(())
    }

  private def badPathId(name: String, requestId: String): Response =
    val detail = s"$name must match the $name id pattern."
    Problems.invalid(requestId, detail, Problems.field(detail, name))

  private def requestIdOf(request: Request): String =
    request.header("X-Request-Id") match
      case Some(value) if IdPattern.isRequestId(value) => value
      case _                                            => ids.requestId()

  /** Only a found sample may be cached: a sample id never names another value. */
  private def cacheOf(outcome: Outcome): String =
    val response = outcome.response
    outcome.route match
      case Some(Route.Sample(_, _, _)) if response.statusCode == 200 && !Problems.isProblem(response) =>
        PlatformServer.ImmutableCache
      case _ => PlatformServer.NoStore

  private def stamp(response: Response, requestId: String, cache: String): Response =
    response.setHeader("X-Request-Id", requestId).setHeader("Cache-Control", cache)

  private def awaitReady(server: HttpServer): Unit =
    val latch = new CountDownLatch(1)
    server.whenReady.run(_ => latch.countDown())
    if !latch.await(PlatformServer.BindTimeoutSeconds, TimeUnit.SECONDS) then
      server.stop()
      throw IllegalStateException("The server did not bind.")

  private final case class Outcome(route: Option[Route], response: Response)
end PlatformServer

object PlatformServer:
  val BindTimeoutSeconds: Long = 10L
  val ImmutableMaxAgeSeconds: Long = 31536000L
  private val NoStore = "no-store"
  private val ImmutableCache = s"private, max-age=$ImmutableMaxAgeSeconds, immutable"
