package com.worxbend.chillmate.platform.dash

import wvlet.uni.http.HttpSyncClient

import java.util.concurrent.atomic.AtomicInteger
import scala.annotation.tailrec
import scala.annotation.targetName
import scala.util.Using
import scala.util.control.NonFatal

/** Reads GET /v1. noRetry, so this dashboard does not add a second retry layer.
  * shortcut: page size 100, connect 5s, read 10s. Follow further pages when a list exceeds 100.
  */
object ApiClient:
  private val PageSize: Int = 100
  private val ClosingBit: Int = Int.MinValue
  private val LeaseCountMask: Int = Int.MaxValue

  def open(): HttpSyncClient = DashHttp.open()

  /** Parses rawOrigin before opening the client, then leases the client across loader calls without blocking
    * shutdown. Synchronous callers close the client before returning; async callers defer close until the last
    * in-flight load finishes and skip any new loads once shutdown begins.
    */
  def withLoader[A](rawOrigin: String, openClient: () => HttpSyncClient = () => open())(
      use: (() => DashView) => A
  ): A =
    OriginChoice.parse(rawOrigin) match
      case Left(failure) =>
        use(() => DashView.Failed(failure))
      case Right(origin) =>
        withLeasedClient(openClient(), origin)(use)

  private enum LeaseRelease:
    case Reader
    case Owner

  private def withPrimaryError[A](body: => A)(onExit: Option[Throwable] => Unit): A =
    var primary: Option[Throwable] = None
    try body
    catch
      case error: Throwable =>
        primary = Some(error)
        throw error
    finally onExit(primary)

  private def withLeasedClient[A](client: HttpSyncClient, origin: Origin)(use: (() => DashView) => A): A =
    val lease = new ClientLease(client)
    val load: () => DashView = () =>
      lease.withClient(DashView.Failed(DashFailure.Unreachable))(leased => ApiClient.load(leased, origin))
    withPrimaryError(use(load))(lease.releaseOwner)

  def load(origin: String): DashView =
    OriginChoice.parse(origin) match
      case Left(failure) => DashView.Failed(failure)
      case Right(base)   => load(base)

  @targetName("loadOrigin")
  def load(base: Origin): DashView =
    Using.resource(open())(client => load(client, base))

  def load(client: HttpSyncClient, origin: String): DashView =
    OriginChoice.parse(origin) match
      case Left(failure) => DashView.Failed(failure)
      case Right(base)   => load(client, base)

  @targetName("loadClientOrigin")
  def load(client: HttpSyncClient, base: Origin): DashView =
    read(client, base)

  private def read(client: HttpSyncClient, base: Origin): DashView =
    val loaded =
      for
        body <- fetchDocument(client, hubsUrl(base))
        hubs <- DashJson.hubs(body)
        cards <- hubCards(client, base, hubs)
      yield finished(cards)
    loaded.fold(DashView.Failed(_), identity)

  /** One sensor request per hub, in order. The first failure stops the walk. */
  private def hubCards(client: HttpSyncClient, base: Origin, hubs: Page[HubRef]): Either[DashFailure, Page[HubCard]] =
    val cards = Vector.newBuilder[HubCard]

    @tailrec
    def loop(index: Int, hasMore: Boolean): Either[DashFailure, Page[HubCard]] =
      if index >= hubs.rows.length then Right(Page(cards.result(), hasMore))
      else
        val hub = hubs.rows(index)
        sensorPage(client, base, hub.name) match
          case Left(failure) => Left(failure)
          case Right(sensors) =>
            cards += HubCard(hub.name, hub.metricsUrl, sensors.rows)
            loop(index + 1, hasMore || sensors.hasMore)

    loop(0, hubs.hasMore)

  private def sensorPage(client: HttpSyncClient, base: Origin, name: HubName): Either[DashFailure, Page[SensorCard]] =
    fetchDocument(client, sensorsUrl(base, name)).flatMap(DashJson.sensors)

  private def finished(cards: Page[HubCard]): DashView =
    if cards.rows.isEmpty && !cards.hasMore then DashView.Empty else DashView.Ready(cards.rows, cards.hasMore)

  private def fetchDocument(client: HttpSyncClient, url: String): Either[DashFailure, String] =
    DashHttp.body(client, url).flatMap { reply =>
      if reply.statusCode == 200 then Right(reply.body)
      else Left(DashJson.failure(reply.statusCode, reply.body))
    }

  private def hubsUrl(base: Origin): String = s"${base.value}/v1/hubs?page_size=$PageSize"

  private def sensorsUrl(base: Origin, name: HubName): String =
    s"${base.value}/v1/${name.value}/sensors?page_size=$PageSize"

  private final class ClientLease(client: HttpSyncClient):
    // Initial count = 1 represents the enclosing `withLoader` owner; ClosingBit marks shutdown.
    private val state = new AtomicInteger(1)

    def withClient[A](onClosed: => A)(action: HttpSyncClient => A): A =
      if !tryAcquire() then onClosed
      else withPrimaryError(action(client))(release(LeaseRelease.Reader, _))

    def releaseOwner(primary: Option[Throwable]): Unit =
      release(LeaseRelease.Owner, primary)

    @tailrec
    private def tryAcquire(): Boolean =
      val current = state.get()
      if (current & ClosingBit) != 0 || current <= 0 || current == Int.MaxValue then false
      else if state.compareAndSet(current, current + 1) then true
      else tryAcquire()

    @tailrec
    private def release(role: LeaseRelease, primary: Option[Throwable]): Unit =
      val current = state.get()
      val count = current & LeaseCountMask
      val isDuplicateOwner =
        role match
          case LeaseRelease.Owner  => (current & ClosingBit) != 0
          case LeaseRelease.Reader => false
      if count <= 0 || isDuplicateOwner then ()
      else
        val nextCount = count - 1
        val closingFlag =
          role match
            case LeaseRelease.Owner  => ClosingBit
            case LeaseRelease.Reader => current & ClosingBit
        val next = closingFlag | nextCount
        if state.compareAndSet(current, next) then
          if nextCount == 0 then closeClient(primary)
        else release(role, primary)

    private def closeClient(primary: Option[Throwable]): Unit =
      val wasInterrupted = Thread.interrupted()
      try client.close()
      catch
        case NonFatal(closeError) =>
          primary match
            case Some(primaryErr) =>
              if closeError ne primaryErr then primaryErr.addSuppressed(closeError)
            case None =>
              throw closeError
      finally
        if wasInterrupted then Thread.currentThread().interrupt()
