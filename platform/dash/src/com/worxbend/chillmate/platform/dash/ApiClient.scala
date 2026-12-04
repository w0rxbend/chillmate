package com.worxbend.chillmate.platform.dash

import wvlet.uni.control.Control
import wvlet.uni.http.Http
import wvlet.uni.http.HttpException
import wvlet.uni.http.HttpSyncClient
import wvlet.uni.http.Request
import wvlet.uni.http.Response

import java.io.IOException

/** Reads GET /v1. noRetry, so this dashboard does not add a second retry layer.
  * shortcut: page size 100, connect 5s, read 10s. Follow further pages when a list exceeds 100.
  */
object ApiClient:
  private val PageSize: Int = 100
  private val ConnectTimeoutMillis: Long = 5000L
  private val ReadTimeoutMillis: Long = 10000L
  private val MaxBodyChars: Int = 1048576

  def load(origin: String): DashView =
    OriginChoice.parse(origin) match
      case Left(failure) => DashView.Failed(failure)
      case Right(base)   => Control.withResource(open())(client => read(client, base))

  private def open(): HttpSyncClient =
    Http.client
      .withConnectTimeoutMillis(ConnectTimeoutMillis)
      .withReadTimeoutMillis(ReadTimeoutMillis)
      .noFollowRedirects
      .noRetry
      .newSyncClient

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
    hubs.rows.foldLeft[Either[DashFailure, Page[HubCard]]](Right(Page(Vector.empty, hubs.hasMore))) { (acc, hub) =>
      acc.flatMap(done => sensorPage(client, base, hub.name).map(sensors => withHub(done, hub, sensors)))
    }

  private def withHub(done: Page[HubCard], hub: HubRef, sensors: Page[SensorCard]): Page[HubCard] =
    Page(done.rows :+ HubCard(hub.name, hub.metricsUrl, sensors.rows), done.hasMore || sensors.hasMore)

  private def sensorPage(client: HttpSyncClient, base: Origin, name: HubName): Either[DashFailure, Page[SensorCard]] =
    document(client, sensorsUrl(base, name)).flatMap(DashJson.sensors)

  private def finished(cards: Page[HubCard]): DashView =
    if cards.rows.isEmpty && !cards.hasMore then DashView.Empty else DashView.Ready(cards.rows, cards.hasMore)

  private def document(client: HttpSyncClient, url: String): Either[DashFailure, String] =
    body(client, url).flatMap { (status, text) =>
      if status == 200 then Right(text) else Left(DashJson.failure(status, text))
    }

  private def body(client: HttpSyncClient, url: String): Either[DashFailure, (Int, String)] =
    try payload(client.send(Request.get(url)))
    catch
      case http: HttpException =>
        http.response match
          case Some(response) => payload(response)
          case None           => Left(DashFailure.Unreachable)
      case _: IOException => Left(DashFailure.Unreachable)

  private def payload(response: Response): Either[DashFailure, (Int, String)] =
    response.contentAsString match
      case Some(text) if text.length <= MaxBodyChars => Right((response.statusCode, text))
      case _                                         => Left(DashFailure.Rejected)

  private def hubsUrl(base: Origin): String = s"${base.value}/v1/hubs?page_size=$PageSize"

  private def sensorsUrl(base: Origin, name: HubName): String =
    s"${base.value}/v1/${name.value}/sensors?page_size=$PageSize"
