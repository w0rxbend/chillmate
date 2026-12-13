package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.config.ServerConfig
import com.worxbend.chillmate.platform.domain.IdPattern
import com.worxbend.chillmate.platform.domain.IdSource
import com.worxbend.chillmate.platform.scrape.ScrapeService
import com.worxbend.chillmate.platform.store.ReadingStore

import java.time.Clock
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import scala.annotation.tailrec
import scala.util.control.NonFatal
import wvlet.uni.http.Http
import wvlet.uni.http.HttpServer
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.log.LogSupport
import wvlet.uni.rx.Cancelable
import wvlet.uni.rx.OnCompletion
import wvlet.uni.rx.OnFailure
import wvlet.uni.rx.OnNext
import wvlet.uni.rx.Rx
import wvlet.uni.rx.RxRunner

/** The HTTP API server: lifecycle, envelope stamping, and endpoint dispatch. */
final class PlatformServer(
    config: ServerConfig,
    clock: Clock,
    ids: IdSource,
    store: ReadingStore,
    scrapes: ScrapeService,
) extends AutoCloseable,
      LogSupport:
  import PlatformServer.Lifecycle
  import PlatformServer.StartAction

  private val state = new AtomicReference[Lifecycle](Lifecycle.Idle)
  private val gate = new Object
  private val paging = new Paging(store, ids, clock)
  private val idempotency = new Idempotency(store, clock)
  private val hubHandlers = new HubHandlers(store, clock, paging, idempotency)
  private val telemetryHandlers = new TelemetryHandlers(store, scrapes, paging, idempotency)

  @tailrec
  def start(): Unit =
    val action = gate.synchronized {
      state.get match
        case Lifecycle.Closed     => StartAction.Closed
        case Lifecycle.Running(_) => StartAction.Running
        case Lifecycle.Starting(_, ready) =>
          StartAction.AwaitPeer(ready)
        case Lifecycle.Idle =>
          val ready = new CountDownLatch(1)
          val server = Http.server
            .withHost(PlatformServer.LoopbackHost)
            .withPort(config.listenPort)
            .withRxHandler(request => Rx.single(route(request)))
            .start()
          state.set(Lifecycle.Starting(server, ready))
          StartAction.AwaitOwned(server, ready)
    }
    action match
      case StartAction.Closed  => throw IllegalStateException("The server is closed.")
      case StartAction.Running => ()
      case StartAction.AwaitPeer(ready) =>
        awaitPeer(ready)
        start()
      case StartAction.AwaitOwned(server, ready) =>
        finishOwnedStart(server, ready)

  def localPort: Int =
    state.get match
      case Lifecycle.Running(server) => server.localPort
      case _                         => throw IllegalStateException("The server is not started.")

  def close(): Unit =
    val previous = gate.synchronized {
      state.getAndSet(Lifecycle.Closed)
    }
    previous match
      case Lifecycle.Starting(server, ready) =>
        try server.stop()
        finally ready.countDown()
      case Lifecycle.Running(server) =>
        server.stop()
      case Lifecycle.Idle | Lifecycle.Closed =>
        ()

  private def awaitPeer(ready: CountDownLatch): Unit =
    try ready.await()
    catch
      case interrupted: InterruptedException =>
        Thread.currentThread().interrupt()
        throw interrupted

  private def finishOwnedStart(server: HttpServer, ready: CountDownLatch): Unit =
    try
      PlatformServer.awaitReady(server, PlatformServer.BindTimeoutSeconds, TimeUnit.SECONDS)
    catch
      case failure: Throwable =>
        val closed = gate.synchronized {
          state.get match
            case Lifecycle.Starting(current, _) if current eq server =>
              state.set(Lifecycle.Idle)
              false
            case Lifecycle.Closed => true
            case _                => false
        }
        ready.countDown()
        if closed && NonFatal(failure) && !failure.isInstanceOf[InterruptedException] then
          throw IllegalStateException("The server is closed.")
        else throw failure

    val promoted = gate.synchronized {
      state.get match
        case Lifecycle.Starting(current, _) if current eq server =>
          state.set(Lifecycle.Running(server))
          true
        case _ =>
          false
    }
    ready.countDown()
    if !promoted then
      val closedError = new IllegalStateException("The server is closed.")
      PlatformServer.stopSuppressing(server, closedError)
      throw closedError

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
          case RouteResolution.Matched(endpoint)       => Outcome(Some(endpoint), handle(endpoint, request, requestId))

  private def handle(endpoint: Endpoint, request: Request, requestId: String): Response =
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
    val detail = s"$name must match the $name id pattern."
    Problems.invalid(requestId, detail, Problems.field(detail, name))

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

  private enum Lifecycle:
    case Idle
    case Starting(server: HttpServer, ready: CountDownLatch)
    case Running(server: HttpServer)
    case Closed

  private enum StartAction:
    case Closed
    case Running
    case AwaitPeer(ready: CountDownLatch)
    case AwaitOwned(server: HttpServer, ready: CountDownLatch)

  private[http] def awaitReady(server: HttpServer, timeout: Long, unit: TimeUnit): Unit =
    val latch = new CountDownLatch(1)
    val bindFailure = new AtomicReference[Throwable]()
    var subscription: Cancelable = Cancelable.empty
    var primary: Option[Throwable] = None
    try
      try
        subscription = RxRunner.runOnce(server.whenReady) {
          case OnNext(_) =>
            latch.countDown()
          case OnFailure(err) =>
            bindFailure.compareAndSet(null, err)
            latch.countDown()
          case OnCompletion => ()
        }
        if !latch.await(timeout, unit) then throw IllegalStateException("The server did not bind.")
        val observed = bindFailure.get()
        if observed != null then throw observed
      catch
        case failure: Throwable =>
          primary = Some(failure)
          throw failure
      finally
        try subscription.cancel
        catch
          case NonFatal(secondary) =>
            primary match
              case Some(original) => original.addSuppressed(secondary)
              case None           => throw secondary
    catch
      case interrupted: InterruptedException =>
        Thread.currentThread().interrupt()
        stopSuppressing(server, interrupted)
        throw interrupted
      case other: Throwable =>
        stopSuppressing(server, other)
        throw other

  private def stopSuppressing(server: HttpServer, primary: Throwable): Unit =
    try server.stop()
    catch case NonFatal(secondary) => primary.addSuppressed(secondary)
