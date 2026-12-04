package chillmate.platform.board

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
object PlatformRead:
  val PageSize: Int = 100
  val ConnectTimeoutMillis: Long = 5000L
  val ReadTimeoutMillis: Long = 10000L
  val MaxBodyChars: Int = 1048576
  val Unreachable: String = "The platform could not be reached."

  def load(origin: String): BoardView =
    OriginChoice.parse(origin) match
      case Left(detail) => BoardView.Failed(detail)
      case Right(base)  => Control.withResource(open())(client => read(client, base))

  def open(): HttpSyncClient =
    Http.client
      .withConnectTimeoutMillis(ConnectTimeoutMillis)
      .withReadTimeoutMillis(ReadTimeoutMillis)
      .noFollowRedirects
      .noRetry
      .newSyncClient

  private def read(client: HttpSyncClient, base: String): BoardView =
    document(client, hubsUrl(base)) match
      case Left(detail) => BoardView.Failed(detail)
      case Right(body)  => hubs(client, base, body)

  private def hubs(client: HttpSyncClient, base: String, body: String): BoardView =
    BoardJson.hubs(body) match
      case Left(detail)        => BoardView.Failed(detail)
      case Right((rows, more)) => Walk(client, base).cards(rows, Vector.empty, more)

  private final class Walk(client: HttpSyncClient, base: String):
    def cards(remaining: Vector[(String, String)], done: Vector[HubCard], more: Boolean): BoardView =
      remaining.headOption match
        case None       => finished(done, more)
        case Some(hub)  => next(remaining.tail, done, more, hub)

    private def next(
        rest: Vector[(String, String)],
        done: Vector[HubCard],
        more: Boolean,
        hub: (String, String)
    ): BoardView =
      val (name, url) = hub
      oneHub(name, url) match
        case Left(detail)         => BoardView.Failed(detail)
        case Right((card, extra)) => cards(rest, done :+ card, more || extra)

    private def oneHub(name: String, url: String): Either[String, (HubCard, Boolean)] =
      document(client, sensorsUrl(base, name)).flatMap { body =>
        BoardJson.sensors(body).map { (sensors, extra) => (HubCard(name, url, sensors), extra) }
      }

  private def finished(done: Vector[HubCard], more: Boolean): BoardView =
    if done.isEmpty && !more then BoardView.Empty else BoardView.Ready(done, more)

  private def document(client: HttpSyncClient, url: String): Either[String, String] =
    body(client, url).flatMap { (status, text) =>
      if status == 200 then Right(text) else Left(BoardJson.failure(status, text))
    }

  private def body(client: HttpSyncClient, url: String): Either[String, (Int, String)] =
    try payload(client.send(Request.get(url)))
    catch
      case http: HttpException =>
        http.response match
          case Some(response) => payload(response)
          case None           => Left(Unreachable)
      case _: IOException => Left(Unreachable)

  private def payload(response: Response): Either[String, (Int, String)] =
    response.contentAsString match
      case Some(text) if text.length <= MaxBodyChars => Right((response.statusCode, text))
      case _                                         => Left(BoardJson.Rejected)

  private def hubsUrl(base: String): String = s"$base/v1/hubs?page_size=$PageSize"

  private def sensorsUrl(base: String, name: String): String =
    s"$base/v1/$name/sensors?page_size=$PageSize"
