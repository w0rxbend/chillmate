package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.config.ServerConfig
import com.worxbend.chillmate.platform.domain.IdPattern
import com.worxbend.chillmate.platform.domain.IdSource
import com.worxbend.chillmate.platform.scrape.ScrapeService
import com.worxbend.chillmate.platform.store.ReadingStore

import java.time.Clock
import java.util.concurrent.TimeUnit
import scala.util.control.NonFatal
import wvlet.uni.http.HttpServer
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.log.LogSupport

/** The HTTP API server: lifecycle delegation, envelope stamping, and endpoint dispatch. */
final class PlatformServer(
    config: ServerConfig,
    clock: Clock,
    ids: IdSource,
    store: ReadingStore,
    scrapes: ScrapeService,
) extends AutoCloseable,
      LogSupport:
  private val paging = new Paging(store, ids, clock)
  private val idempotency = new Idempotency(store, clock)
  private val hubHandlers = new HubHandlers(store, clock, paging, idempotency)
  private val telemetryHandlers = new TelemetryHandlers(store, scrapes, paging, idempotency)
  private val lifecycle = new ServerLifecycle(config.listenPort, route)

  def start(): Unit = lifecycle.start()

  def localPort: Int = lifecycle.localPort

  def close(): Unit = lifecycle.close()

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
      case Some(route) =>
        route.resolve(request.method) match
          case RouteResolution.MethodNotAllowed(allow) => Outcome(None, Problems.methodNotAllowed(requestId, allow))
          case RouteResolution.InvalidPathId(name)     => Outcome(None, badPathId(name, requestId))
          case RouteResolution.Matched(endpoint) =>
            Outcome(Some(endpoint), invokeEndpoint(endpoint, request, requestId))

  private def invokeEndpoint(endpoint: Endpoint, request: Request, requestId: String): Response =
    endpoint match
      case Endpoint.ListHubs                   => hubHandlers.listHubs(request, requestId)
      case Endpoint.CreateHub                  => hubHandlers.createHub(request, requestId)
      case Endpoint.GetHub(id)                 => hubHandlers.getHub(id, request, requestId)
      case Endpoint.PatchHub(id)               => hubHandlers.patchHub(id, request, requestId)
      case Endpoint.DeleteHub(id)              => hubHandlers.deleteHub(id, request, requestId)
      case Endpoint.ScrapeHub(id)              => telemetryHandlers.scrapeHub(id, request, requestId)
      case Endpoint.ListSensors(hub)           => telemetryHandlers.listSensors(hub, request, requestId)
      case Endpoint.GetSensor(hub, sensor)     => telemetryHandlers.getSensor(hub, sensor, request, requestId)
      case Endpoint.ListSamples(hub, sensor)   => telemetryHandlers.listSamples(hub, sensor, request, requestId)
      case sample: Endpoint.GetSample          => telemetryHandlers.getSample(sample, request, requestId)
      case Endpoint.ListScrapes(hub)           => telemetryHandlers.listScrapes(hub, request, requestId)
      case Endpoint.GetScrape(hub, scrape)     => telemetryHandlers.getScrape(hub, scrape, request, requestId)

  private def badPathId(name: String, requestId: String): Response =
    Problems.invalidParameter(requestId, name, s"$name must match the $name id pattern.")

  private def requestIdOf(request: Request): String =
    request.headerValues("X-Request-Id") match
      case Seq(value) if IdPattern.isRequestId(value) => value
      case _                                          => ids.requestId()

  /** Only a found sample may be cached: a sample id never names another value. */
  private def cacheOf(outcome: Outcome): String =
    val response = outcome.response
    outcome.endpoint match
      case Some(Endpoint.GetSample(_, _, _)) if response.statusCode == 200 && !Problems.isProblem(response) =>
        PlatformServer.ImmutableCache
      case _ => PlatformServer.NoStore

  private def stamp(response: Response, requestId: String, cache: String): Response =
    response.setHeader("X-Request-Id", requestId).setHeader("Cache-Control", cache)

  private final case class Outcome(endpoint: Option[Endpoint], response: Response)
end PlatformServer

object PlatformServer:
  val BindTimeoutSeconds: Long = 10L
  val ImmutableMaxAgeSeconds: Long = 31536000L
  val LoopbackHost: String = "127.0.0.1"
  private val NoStore = "no-store"
  private val ImmutableCache = s"private, max-age=$ImmutableMaxAgeSeconds, immutable"

  private[http] def awaitReady(server: HttpServer, timeout: Long, unit: TimeUnit): Unit =
    ServerLifecycle.awaitReady(server, timeout, unit)
