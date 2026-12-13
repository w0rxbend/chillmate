package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.domain.HubId
import com.worxbend.chillmate.platform.domain.HubRecord
import com.worxbend.chillmate.platform.domain.ResourceId
import com.worxbend.chillmate.platform.domain.SampleQuery
import com.worxbend.chillmate.platform.domain.ScrapeRecord
import com.worxbend.chillmate.platform.domain.SensorId
import com.worxbend.chillmate.platform.scrape.ScrapeAttempt
import com.worxbend.chillmate.platform.scrape.ScrapeService
import com.worxbend.chillmate.platform.store.ReadingStore

import wvlet.uni.http.Request
import wvlet.uni.http.Response

/** Endpoint handlers for scraping and reading hub sensors, samples, and scrapes. */
private[http] final class TelemetryHandlers(
    store: ReadingStore,
    scrapes: ScrapeService,
    paging: Paging,
    idempotency: Idempotency,
):
  def scrapeHub(id: HubId, request: Request, requestId: String): Response =
    idempotency.withKey(request, requestId) { key =>
      val validated = for
        _ <- QueryParams.read(request, Set.empty, requestId)
        _ <- RequestArguments.emptyScrapeBody(request, requestId)
        hub <- store.findHub(id).toRight(Problems.notFound(requestId))
      yield hub
      validated match
        case Left(problem) =>
          idempotency.complete(key, problem)
          problem
        case Right(hub) => storeScrape(hub, key, requestId)
    }

  def listSensors(hub: HubId, request: Request, requestId: String): Response =
    val listing = Paging.sensors(hub)
    val listed = for
      query <- QueryParams.read(request, Paging.Params, requestId)
      page <- Paging.pageRequest(query, requestId)
      _ <- requireHub(hub, requestId)
      rawKey <- paging.resolveCursor(page.token, listing, requestId)
      after <- Paging.sensorKey(rawKey, requestId)
    yield
      val rows = store.listSensors(hub, after, page.size + 1)
      val pageSensors = rows.take(page.size)
      val latestBySensor = store.latestSamplesForHub(hub, pageSensors.map(_.sensorId))
      paging.issuePageResponse(rows, page.size, listing)(
        _.sensorId.value,
        sensor => WireJson.sensor(sensor, latestBySensor.getOrElse(sensor.sensorId, Vector.empty)),
      )
    listed.merge

  def getSensor(hub: HubId, sensor: SensorId, request: Request, requestId: String): Response =
    val found = for
      _ <- QueryParams.read(request, Set.empty, requestId)
      _ <- requireHub(hub, requestId)
      record <- store.findSensor(hub, sensor).toRight(Problems.notFound(requestId))
    yield Response.ok.withJsonContent(WireJson.sensor(record, store.latestSamples(hub, sensor)))
    found.merge

  def listSamples(hub: HubId, sensor: SensorId, request: Request, requestId: String): Response =
    val listed = for
      query <- QueryParams.read(request, RequestArguments.SampleParams, requestId)
      page <- Paging.pageRequest(query, requestId)
      window <- RequestArguments.sampleWindow(query, requestId)
      _ <- requireSensor(hub, sensor, requestId)
      response <- samplePage(SampleQuery(hub, sensor, window, None, page.size + 1), page, requestId)
    yield response
    listed.merge

  def getSample(target: Endpoint.GetSample, request: Request, requestId: String): Response =
    val found = for
      _ <- QueryParams.read(request, Set.empty, requestId)
      _ <- requireSensor(target.hub, target.sensor, requestId)
      record <- store.findSample(target.hub, target.sensor, target.sample).toRight(Problems.notFound(requestId))
    yield Response.ok.withJsonContent(WireJson.sample(record))
    found.merge

  def listScrapes(hub: HubId, request: Request, requestId: String): Response =
    val listing = Paging.scrapes(hub)
    val listed = for
      query <- QueryParams.read(request, Paging.Params, requestId)
      page <- Paging.pageRequest(query, requestId)
      _ <- requireHub(hub, requestId)
      rawKey <- paging.resolveCursor(page.token, listing, requestId)
      after <- Paging.scrapeKey(rawKey, requestId)
    yield
      val rows = store.listScrapes(hub, after, page.size + 1)
      paging.issuePageResponse(rows, page.size, listing)(Paging.scrapeSortKey, WireJson.scrape)
    listed.merge

  def getScrape(hub: HubId, scrape: ResourceId, request: Request, requestId: String): Response =
    val found = for
      _ <- QueryParams.read(request, Set.empty, requestId)
      _ <- requireHub(hub, requestId)
      record <- store.findScrape(hub, scrape).toRight(Problems.notFound(requestId))
    yield Response.ok.withJsonContent(WireJson.scrape(record))
    found.merge

  /** A stored scrape completes the key in the same transaction; missing hubs cache 404;
    * transient rejections release it for retry.
    */
  private def storeScrape(hub: HubRecord, key: Option[String], requestId: String): Response =
    val writer = key.map(value => (saved: ScrapeRecord) => Idempotency.snapshot(value, createdScrape(hub.id, saved)))
    scrapes.scrape(hub, writer) match
      case ScrapeAttempt.Stored(saved) => createdScrape(hub.id, saved)
      case ScrapeAttempt.MissingHub =>
        val problem = Problems.notFound(requestId)
        idempotency.complete(key, problem)
        problem
      case ScrapeAttempt.Shed =>
        idempotency.abandonKey(key)
        Problems.shed(requestId)
      case ScrapeAttempt.Open =>
        idempotency.abandonKey(key)
        Problems.paused(requestId)

  private def samplePage(query: SampleQuery, page: PageRequest, requestId: String): Either[Response, Response] =
    val listing = Paging.samples(query)
    for
      rawKey <- paging.resolveCursor(page.token, listing, requestId)
      after <- Paging.sampleKey(rawKey, requestId)
    yield
      val rows = store.listSamples(query.copy(after = after))
      paging.issuePageResponse(rows, page.size, listing)(Paging.sampleSortKey, WireJson.sample)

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
