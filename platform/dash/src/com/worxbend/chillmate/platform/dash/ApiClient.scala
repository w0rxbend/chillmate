package com.worxbend.chillmate.platform.dash

import wvlet.uni.http.Http
import wvlet.uni.http.HttpAsyncChannel
import wvlet.uni.http.HttpChannel
import wvlet.uni.http.HttpChannelFactory
import wvlet.uni.http.HttpClientConfig
import wvlet.uni.http.HttpContent
import wvlet.uni.http.HttpException
import wvlet.uni.http.HttpMaxRetryException
import wvlet.uni.http.HttpSyncClient
import wvlet.uni.http.Request
import wvlet.uni.http.Response

import java.io.IOException
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import scala.annotation.tailrec
import scala.util.Using

/** Reads GET /v1. noRetry, so this dashboard does not add a second retry layer.
  * shortcut: page size 100, connect 5s, read 10s. Follow further pages when a list exceeds 100.
  */
object ApiClient:
  private val PageSize: Int = 100
  private val ConnectTimeoutMillis: Long = 5000L
  private val ReadTimeoutMillis: Long = 10000L
  private val MaxBodyChars: Int = 1048576
  private val MaxBodyBytes: Long = MaxBodyChars.toLong * 3L
  private val StreamBufferChars: Int = 8192

  private enum BodyRead:
    case Empty
    case Text(value: String)
    case Oversized

  def open(): HttpSyncClient =
    val config = Http.client
      .withConnectTimeoutMillis(ConnectTimeoutMillis)
      .withReadTimeoutMillis(ReadTimeoutMillis)
      .noFollowRedirects
      .noRetry
    config
      .withChannelFactory(guardNullIoMessages(config.channelFactory))
      .newSyncClient

  // wvlet.uni's HttpMaxRetryException.fromCause unwraps root cause and calls HttpContent.text(cause.getMessage),
  // which throws NPE when Java's HttpClient raises a ConnectException with a null message.
  // Intentionally omit `io` as cause so the unwrapper does not reach the null-message ConnectException.
  private def guardNullIoMessages(factory: HttpChannelFactory): HttpChannelFactory =
    new HttpChannelFactory:
      override def newChannel: HttpChannel =
        val delegate = factory.newChannel
        new HttpChannel:
          override def send(request: Request, config: HttpClientConfig): Response =
            try delegate.send(request, config)
            catch
              case io: IOException =>
                val message = Option(io.getMessage).filter(_.nonEmpty).getOrElse(io.getClass.getSimpleName)
                throw new IOException(message)
          override def close(): Unit = delegate.close()

      override def newAsyncChannel: HttpAsyncChannel = factory.newAsyncChannel

  def load(origin: String): DashView =
    OriginChoice.parse(origin) match
      case Left(failure) => DashView.Failed(failure)
      case Right(base)   => Using.resource(open())(client => read(client, base))

  def load(client: HttpSyncClient, origin: String): DashView =
    OriginChoice.parse(origin) match
      case Left(failure) => DashView.Failed(failure)
      case Right(base)   => read(client, base)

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
      case maxRetry: HttpMaxRetryException => maxRetryFailure(maxRetry)
      case http: HttpException             => httpFailure(http)
      case _: IOException                  => Left(DashFailure.Unreachable)

  // HttpMaxRetryException.fromCause synthesizes an HTTP 500 response for IOException causes,
  // so transport errors must be unwrapped before consulting error.response.
  @tailrec
  private def maxRetryFailure(error: HttpMaxRetryException): Either[DashFailure, (Int, String)] =
    error.getCause match
      case _: IOException => Left(DashFailure.Unreachable)
      case _: InterruptedException =>
        Thread.currentThread().interrupt()
        Left(DashFailure.Unreachable)
      case http: HttpException                        => httpFailure(http)
      case inner: HttpMaxRetryException if inner ne error => maxRetryFailure(inner)
      case _ =>
        Option(error.response) match
          case Some(response) if response.statusCode > 0 => payload(response)
          case _                                         => Left(DashFailure.Unreachable)

  private def httpFailure(http: HttpException): Either[DashFailure, (Int, String)] =
    http.response match
      case Some(response) => payload(response)
      case None =>
        http.statusCode.filter(_ > 0) match
          case Some(code) => Left(DashFailure.Status(code))
          case None       => Left(DashFailure.Unreachable)

  private def payload(response: Response): Either[DashFailure, (Int, String)] =
    readContent(response.content) match
      case BodyRead.Text(text)                          => Right((response.statusCode, text))
      case BodyRead.Empty if response.statusCode != 200 => Right((response.statusCode, ""))
      case BodyRead.Empty | BodyRead.Oversized          => Left(DashFailure.Rejected)

  private def readContent(content: HttpContent): BodyRead =
    content match
      case HttpContent.Empty               => BodyRead.Empty
      case stream: HttpContent.StreamContent => readStream(stream)
      case text: HttpContent.TextContent   => boundText(text.text)
      case bytes: HttpContent.ByteContent  => readBytes(bytes)
      case other                           => readFallback(other)

  private def readStream(stream: HttpContent.StreamContent): BodyRead =
    val input = stream.openStream
    if stream.length > MaxBodyBytes then Using.resource(input)(_ => BodyRead.Oversized)
    else Using.resource(new InputStreamReader(input, StandardCharsets.UTF_8))(readBounded)

  private def readBounded(reader: InputStreamReader): BodyRead =
    val buffer = new Array[Char](StreamBufferChars)
    val out = new StringBuilder
    var read = reader.read(buffer)
    var oversized = false
    while read != -1 && !oversized do
      if out.length + read > MaxBodyChars then oversized = true
      else
        out.appendAll(buffer, 0, read)
        read = reader.read(buffer)
    if oversized then BodyRead.Oversized
    else if out.isEmpty then BodyRead.Empty
    else BodyRead.Text(out.toString)

  private def readBytes(bytes: HttpContent.ByteContent): BodyRead =
    if bytes.bytes.isEmpty then BodyRead.Empty
    else if bytes.bytes.length.toLong > MaxBodyBytes then BodyRead.Oversized
    else bytes.asString.fold(BodyRead.Empty)(boundText)

  private def readFallback(content: HttpContent): BodyRead =
    if content.length > MaxBodyBytes then BodyRead.Oversized
    else content.asString.fold(BodyRead.Empty)(boundText)

  private def boundText(text: String): BodyRead =
    if text.isEmpty then BodyRead.Empty
    else if text.length > MaxBodyChars then BodyRead.Oversized
    else BodyRead.Text(text)

  private def hubsUrl(base: Origin): String = s"${base.value}/v1/hubs?page_size=$PageSize"

  private def sensorsUrl(base: Origin, name: HubName): String =
    s"${base.value}/v1/${name.value}/sensors?page_size=$PageSize"
