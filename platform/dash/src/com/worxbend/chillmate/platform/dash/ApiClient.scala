package com.worxbend.chillmate.platform.dash

import wvlet.uni.http.HttpSyncClient

import scala.annotation.tailrec
import scala.annotation.targetName
import scala.util.Using

/** Reads GET /v1. noRetry, so this dashboard does not add a second retry layer.
  * shortcut: page size 100, connect 5s, read 10s. Follow further pages when a list exceeds 100.
  */
object ApiClient:
  private val PageSize: Int = 100

  def open(): HttpSyncClient = DashHttp.open()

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
        body <- document(client, hubsUrl(base))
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
    document(client, sensorsUrl(base, name)).flatMap(DashJson.sensors)

  private def finished(cards: Page[HubCard]): DashView =
    if cards.rows.isEmpty && !cards.hasMore then DashView.Empty else DashView.Ready(cards.rows, cards.hasMore)

  private def document(client: HttpSyncClient, url: String): Either[DashFailure, String] =
    DashHttp.body(client, url).flatMap { reply =>
      if reply.statusCode == 200 then Right(reply.body)
      else Left(DashJson.failure(reply.statusCode, reply.body))
    }

  private def hubsUrl(base: Origin): String = s"${base.value}/v1/hubs?page_size=$PageSize"

  private def sensorsUrl(base: Origin, name: HubName): String =
    s"${base.value}/v1/${name.value}/sensors?page_size=$PageSize"
