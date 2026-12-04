package chillmate.platform.http

import chillmate.platform.domain.*
import chillmate.platform.parse.ExpositionParser
import chillmate.platform.scrape.MetricsFetcher
import chillmate.platform.scrape.ScrapeAttempt
import chillmate.platform.scrape.ScrapeConfig
import chillmate.platform.scrape.ScrapeService
import chillmate.platform.store.ReadingStore

import wvlet.uni.http.Http
import wvlet.uni.http.HttpMethod
import wvlet.uni.http.HttpServer
import wvlet.uni.http.HttpStatus
import wvlet.uni.http.Request
import wvlet.uni.http.Response
import wvlet.uni.json.JSON
import wvlet.uni.json.JSONParseException
import wvlet.uni.rx.Rx
import JSON.*

import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import scala.util.control.NonFatal

final class PlatformServer(
    config: ScrapeConfig,
    clock: Clock,
    ids: IdSource,
    store: ReadingStore,
    parser: ExpositionParser,
    fetcher: MetricsFetcher
) extends AutoCloseable:
  private val scrapes = new ScrapeService(fetcher, parser, store, clock, ids)
  private val current = new AtomicReference[Option[HttpServer]](None)
  private val openKey = new AtomicReference[Option[String]](None)
  private val gate = new Object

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
    openKey.set(None)
    try
      val outcome = dispatch(request, requestId)
      stamp(outcome.response, requestId, cacheOf(outcome))
    catch
      case NonFatal(_) =>
        openKey.get.foreach(store.abandonIdempotency)
        stamp(Problems.internal(requestId), requestId, "no-store")

  private def dispatch(request: Request, requestId: String): Outcome =
    val path = httpPath(request.path)
    matchPath(path) match
      case None =>
        Outcome(None, Problems.notFound(requestId))
      case Some(target) if !permitted(target, request.method) =>
        Outcome(Some(target), Problems.methodNotAllowed(requestId, allow(target)))
      case Some(target) =>
        checkIds(target, requestId) match
          case Some(problem) => Outcome(Some(target), problem)
          case None          => Outcome(Some(target), handle(target, request, requestId))

  private def handle(target: Target, request: Request, requestId: String): Response =
    target match
      case Target.Hubs =>
        request.method match
          case HttpMethod.GET  => listHubs(request, requestId)
          case HttpMethod.POST => createHub(request, requestId)
          case _               => Problems.methodNotAllowed(requestId, allow(target))
      case Target.Hub(id) =>
        request.method match
          case HttpMethod.GET    => getHub(id, requestId)
          case HttpMethod.PATCH  => patchHub(id, request, requestId)
          case HttpMethod.DELETE => deleteHub(id, request, requestId)
          case _                 => Problems.methodNotAllowed(requestId, allow(target))
      case Target.Scrape(id) =>
        scrapeHub(id, request, requestId)
      case Target.Sensors(hub) =>
        listSensors(hub, request, requestId)
      case Target.Sensor(hub, sensor) =>
        getSensor(hub, sensor, requestId)
      case Target.Samples(hub, sensor) =>
        listSamples(hub, sensor, request, requestId)
      case Target.Sample(hub, sensor, sample) =>
        getSample(hub, sensor, sample, requestId)
      case Target.Scrapes(hub) =>
        listScrapes(hub, request, requestId)
      case Target.OneScrape(hub, scrape) =>
        getScrape(hub, scrape, requestId)

  private def listHubs(request: Request, requestId: String): Response =
    queryMap(request, Set("page_size", "page_token"), requestId) match
      case Left(problem) => problem
      case Right(query) =>
        pageRequest(query, requestId) match
          case Left(problem) => problem
          case Right(page) =>
            resolveCursor(page.token, "hubs", "hubs", requestId) match
              case Left(problem) => problem
              case Right(after) =>
                val rows = store.listHubs(after, page.size + 1)
                pageOf(rows, page.size, "hubs", "hubs", hub => hub.id, hub => WireJson.hub(hub))

  private def createHub(request: Request, requestId: String): Response =
    withIdempotency(request, requestId) { key =>
      queryMap(request, Set("hub_id"), requestId) match
        case Left(problem) => remember(key, problem)
        case Right(query) =>
          query.get("hub_id") match
            case None =>
              remember(key, Problems.invalid(requestId, "hub_id is required.", Problems.field("hub_id is required.", "hub_id")))
            case Some(id) if !IdPattern.isHub(id) =>
              val detail = "hub_id must match the hub id pattern."
              remember(key, Problems.invalid(requestId, detail, Problems.field(detail, "hub_id")))
            case Some(id) =>
              jsonBody(request, requestId, false) match
                case Left(problem) => remember(key, problem)
                case Right(fields) =>
                  createFrom(id, fields, key, requestId)
    }

  private def createFrom(
      id: String,
      fields: Seq[(String, JSONValue)],
      key: Option[String],
      requestId: String
  ): Response =
    unknown(fields, Set("metrics_url"), requestId) match
      case Some(problem) => remember(key, problem)
      case None =>
        stringField(fields, "metrics_url") match
          case None =>
            val detail = "metrics_url is required."
            remember(key, Problems.invalid(requestId, detail, Problems.pointer(detail, "#/metrics_url")))
          case Some(url) =>
            MetricsUrl.accept(url) match
              case None =>
                remember(key, Problems.invalid(requestId, Problems.MetricsUrl, Problems.pointer(Problems.MetricsUrl, "#/metrics_url")))
              case Some(accepted) =>
                val now = clock.instant()
                val hub = HubRecord(id, accepted, now, now)
                val writer = key.map(value => (saved: HubRecord) => idempotency(value, createdHub(saved)))
                store.insertHub(hub, writer) match
                  case Left(_) => remember(key, Problems.alreadyExists(requestId))
                  case Right(saved) =>
                    openKey.set(None)
                    createdHub(saved)

  private def getHub(id: String, requestId: String): Response =
    store.findHub(id) match
      case Some(hub) => Response.ok.withJsonContent(WireJson.hub(hub))
      case None      => Problems.notFound(requestId)

  private def patchHub(id: String, request: Request, requestId: String): Response =
    queryMap(request, Set("update_mask"), requestId) match
      case Left(problem) => problem
      case Right(query) =>
        jsonBody(request, requestId, false) match
          case Left(problem) => problem
          case Right(fields) =>
            unknown(fields, Set("metrics_url"), requestId) match
              case Some(problem) => problem
              case None =>
                mask(query.get("update_mask"), fields, requestId) match
                  case Left(problem) => problem
                  case Right(None) =>
                    store.findHub(id) match
                      case Some(hub) => Response.ok.withJsonContent(WireJson.hub(hub))
                      case None      => Problems.notFound(requestId)
                  case Right(Some(url)) =>
                    store.updateMetricsUrl(id, url, clock.instant()) match
                      case Some(hub) => Response.ok.withJsonContent(WireJson.hub(hub))
                      case None      => Problems.notFound(requestId)

  private def deleteHub(id: String, request: Request, requestId: String): Response =
    queryMap(request, Set("force"), requestId) match
      case Left(problem) => problem
      case Right(query) =>
        forceOf(query.get("force"), requestId) match
          case Left(problem) => problem
          case Right(force) =>
            store.deleteHub(id, force) match
              case DeleteResult.Missing => Problems.notFound(requestId)
              case DeleteResult.Blocked => Problems.failedPrecondition(requestId)
              case DeleteResult.Deleted => Response.noContent

  private def scrapeHub(id: String, request: Request, requestId: String): Response =
    store.findHub(id) match
      case None => Problems.notFound(requestId)
      case Some(hub) =>
        withIdempotency(request, requestId) { key =>
          queryMap(request, Set.empty, requestId) match
            case Left(problem) => remember(key, problem)
            case Right(_) =>
              scrapeBody(request, requestId) match
                case Left(problem) => remember(key, problem)
                case Right(_) =>
                  val writer = key.map(value => (saved: ScrapeRecord) => idempotency(value, createdScrape(hub.id, saved)))
                  scrapes.scrape(hub, writer) match
                    case ScrapeAttempt.Stored(saved) =>
                      openKey.set(None)
                      createdScrape(hub.id, saved)
                    case ScrapeAttempt.Shed => remember(key, Problems.shed(requestId))
                    case ScrapeAttempt.Open => remember(key, Problems.paused(requestId))
        }

  private def listSensors(hub: String, request: Request, requestId: String): Response =
    requireHub(hub, requestId) match
      case Some(problem) => problem
      case None =>
        queryMap(request, Set("page_size", "page_token"), requestId) match
          case Left(problem) => problem
          case Right(query) =>
            pageRequest(query, requestId) match
              case Left(problem) => problem
              case Right(page) =>
                val fingerprint = s"sensors\u001f$hub"
                resolveCursor(page.token, "sensors", fingerprint, requestId) match
                  case Left(problem) => problem
                  case Right(after) =>
                    val rows = store.listSensors(hub, after, page.size + 1)
                    pageOf(
                      rows,
                      page.size,
                      "sensors",
                      fingerprint,
                      sensor => sensor.sensorId,
                      sensor => WireJson.sensor(sensor, store.latestSamples(hub, sensor.sensorId))
                    )

  private def getSensor(hub: String, sensor: String, requestId: String): Response =
    requireHub(hub, requestId) match
      case Some(problem) => problem
      case None =>
        store.findSensor(hub, sensor) match
          case None => Problems.notFound(requestId)
          case Some(record) =>
            Response.ok.withJsonContent(WireJson.sensor(record, store.latestSamples(hub, sensor)))

  private def listSamples(hub: String, sensor: String, request: Request, requestId: String): Response =
    requireSensor(hub, sensor, requestId) match
      case Some(problem) => problem
      case None =>
        queryMap(request, Set("metric", "interval_start", "interval_end", "page_size", "page_token"), requestId) match
          case Left(problem) => problem
          case Right(query) =>
            pageRequest(query, requestId) match
              case Left(problem) => problem
              case Right(page) =>
                bounds(query, requestId) match
                  case Left(problem) => problem
                  case Right(window) =>
                    val fingerprint = sampleFingerprint(hub, sensor, window)
                    resolveCursor(page.token, "samples", fingerprint, requestId) match
                      case Left(problem) => problem
                      case Right(rawKey) =>
                        parseSampleKey(rawKey) match
                          case None =>
                            Problems.invalid(requestId, "page_token must be an opaque token.", Problems.field("page_token must be an opaque token.", "page_token"))
                          case Some(after) =>
                            val rows = store.listSamples(hub, sensor, window.metric, window.start, window.end, after, page.size + 1)
                            pageOf(
                              rows,
                              page.size,
                              "samples",
                              fingerprint,
                              row => s"${TimeText.write(row.observedAt)}\u001f${row.metric}\u001f${row.sampleId}",
                              WireJson.sample
                            )

  private def getSample(hub: String, sensor: String, sample: String, requestId: String): Response =
    requireSensor(hub, sensor, requestId) match
      case Some(problem) => problem
      case None =>
        store.findSample(hub, sensor, sample) match
          case Some(record) => Response.ok.withJsonContent(WireJson.sample(record))
          case None         => Problems.notFound(requestId)

  private def listScrapes(hub: String, request: Request, requestId: String): Response =
    requireHub(hub, requestId) match
      case Some(problem) => problem
      case None =>
        queryMap(request, Set("page_size", "page_token"), requestId) match
          case Left(problem) => problem
          case Right(query) =>
            pageRequest(query, requestId) match
              case Left(problem) => problem
              case Right(page) =>
                val fingerprint = s"scrapes\u001f$hub"
                resolveCursor(page.token, "scrapes", fingerprint, requestId) match
                  case Left(problem) => problem
                  case Right(rawKey) =>
                    parseScrapeKey(rawKey) match
                      case None =>
                        Problems.invalid(requestId, "page_token must be an opaque token.", Problems.field("page_token must be an opaque token.", "page_token"))
                      case Some(after) =>
                        val rows = store.listScrapes(hub, after, page.size + 1)
                        pageOf(
                          rows,
                          page.size,
                          "scrapes",
                          fingerprint,
                          row => s"${TimeText.write(row.startedAt)}\u001f${row.scrapeId}",
                          WireJson.scrape
                        )

  private def getScrape(hub: String, scrape: String, requestId: String): Response =
    requireHub(hub, requestId) match
      case Some(problem) => problem
      case None =>
        store.findScrape(hub, scrape) match
          case Some(record) => Response.ok.withJsonContent(WireJson.scrape(record))
          case None         => Problems.notFound(requestId)

  private def resolveCursor(
      token: Option[String],
      listName: String,
      fingerprint: String,
      requestId: String
  ): Either[Response, Option[String]] =
    token match
      case None => Right(None)
      case Some(value) if !IdPattern.isPageToken(value) =>
        val detail = "page_token must be an opaque token."
        Left(Problems.invalid(requestId, detail, Problems.field(detail, "page_token")))
      case Some(value) =>
        store.findCursor(value) match
          case None =>
            val detail = "page_token must be an opaque token."
            Left(Problems.invalid(requestId, detail, Problems.field(detail, "page_token")))
          case Some(foundList, foundFingerprint, sortKey) =>
            if foundList != listName || foundFingerprint != fingerprint then
              val detail = "page_token does not match this list."
              Left(Problems.invalid(requestId, detail, Problems.field(detail, "page_token")))
            else Right(Some(sortKey))

  private def pageOf[A](
      rows: Vector[A],
      pageSize: Int,
      listName: String,
      fingerprint: String,
      sortKey: A => String,
      encode: A => JSON.JSONValue
  ): Response =
    val extra = rows.length > pageSize
    val kept = if extra then rows.take(pageSize) else rows
    val token =
      if extra && kept.nonEmpty then
        val issued = ids.pageToken()
        store.putCursor(issued, listName, fingerprint, sortKey(kept.last), clock.instant())
        Some(issued)
      else None
    Response.ok.withJsonContent(WireJson.list(listName, kept.map(encode), token))

  private def withIdempotency(request: Request, requestId: String)(effect: Option[String] => Response): Response =
    request.header("Idempotency-Key") match
      case None => effect(None)
      case Some(key) if !IdPattern.isIdempotencyKey(key) =>
        val detail = "Idempotency-Key must be a lowercase UUID."
        Problems.invalid(requestId, detail, Problems.field(detail, "Idempotency-Key"))
      case Some(key) =>
        val bytes = request.content.toContentBytes
        val claim = store.claimIdempotency(
          key,
          request.method.name,
          request.path,
          request.query.getOrElse(""),
          sha256(bytes),
          clock.instant()
        )
        claim match
          case IdempotencyClaim.InFlight => Problems.aborted(requestId)
          case IdempotencyClaim.Mismatch => Problems.reused(requestId)
          case IdempotencyClaim.Replay(status, contentType, body) =>
            replay(status, contentType, body)
          case IdempotencyClaim.Proceed =>
            openKey.set(Some(key))
            effect(Some(key))

  private def remember(key: Option[String], response: Response): Response =
    key.foreach { value =>
      store.completeIdempotency(
        IdempotencyWrite(
          value,
          response.statusCode,
          response.header("Content-Type"),
          response.contentAsBytes.getOrElse(Array.emptyByteArray)
        )
      )
    }
    openKey.set(None)
    response

  private def idempotency(key: String, response: Response): IdempotencyWrite =
    IdempotencyWrite(
      key,
      response.statusCode,
      response.header("Content-Type"),
      response.contentAsBytes.getOrElse(Array.emptyByteArray)
    )

  private def createdHub(hub: HubRecord): Response =
    Response.created.withJsonContent(WireJson.hub(hub)).withLocation(s"/v1/hubs/${hub.id}")

  private def createdScrape(hub: String, scrape: ScrapeRecord): Response =
    Response.created
      .withJsonContent(WireJson.scrape(scrape))
      .withLocation(s"/v1/hubs/$hub/scrapes/${scrape.scrapeId}")

  private def replay(status: Int, contentType: Option[String], body: Array[Byte]): Response =
    val response = Response(HttpStatus.ofCode(status))
    contentType match
      case Some(kind) => response.withContent(wvlet.uni.http.HttpContent.bytes(body, wvlet.uni.http.ContentType(kind)))
      case None       => response

  private def requireHub(id: String, requestId: String): Option[Response] =
    if store.findHub(id).isEmpty then Some(Problems.notFound(requestId)) else None

  private def requireSensor(hub: String, sensor: String, requestId: String): Option[Response] =
    requireHub(hub, requestId).orElse {
      if store.findSensor(hub, sensor).isEmpty then Some(Problems.notFound(requestId)) else None
    }

  private def checkIds(target: Target, requestId: String): Option[Response] =
    def bad(name: String): Response =
      val detail = s"$name must match the $name id pattern."
      Problems.invalid(requestId, detail, Problems.field(detail, name))
    target match
      case Target.Hub(id) if !IdPattern.isHub(id)                         => Some(bad("hub"))
      case Target.Scrape(id) if !IdPattern.isHub(id)                      => Some(bad("hub"))
      case Target.Sensors(id) if !IdPattern.isHub(id)                     => Some(bad("hub"))
      case Target.Sensor(hub, _) if !IdPattern.isHub(hub)                 => Some(bad("hub"))
      case Target.Sensor(_, sensor) if !IdPattern.isSensor(sensor)        => Some(bad("sensor"))
      case Target.Samples(hub, _) if !IdPattern.isHub(hub)                => Some(bad("hub"))
      case Target.Samples(_, sensor) if !IdPattern.isSensor(sensor)       => Some(bad("sensor"))
      case Target.Sample(hub, _, _) if !IdPattern.isHub(hub)              => Some(bad("hub"))
      case Target.Sample(_, sensor, _) if !IdPattern.isSensor(sensor)     => Some(bad("sensor"))
      case Target.Sample(_, _, sample) if !IdPattern.isResource(sample)   => Some(bad("sample"))
      case Target.Scrapes(hub) if !IdPattern.isHub(hub)                   => Some(bad("hub"))
      case Target.OneScrape(hub, _) if !IdPattern.isHub(hub)              => Some(bad("hub"))
      case Target.OneScrape(_, scrape) if !IdPattern.isResource(scrape)   => Some(bad("scrape"))
      case _                                                              => None

  private def mask(
      raw: Option[String],
      fields: Seq[(String, JSONValue)],
      requestId: String
  ): Either[Response, Option[String]] =
    val present = stringField(fields, "metrics_url")
    raw match
      case None =>
        present match
          case None => Right(None)
          case Some(url) =>
            MetricsUrl.accept(url) match
              case Some(accepted) => Right(Some(accepted))
              case None =>
                Left(Problems.invalid(requestId, Problems.MetricsUrl, Problems.pointer(Problems.MetricsUrl, "#/metrics_url")))
      case Some("") => Right(None)
      case Some("*") | Some("metrics_url") =>
        present match
          case None =>
            val detail = "metrics_url is required."
            Left(Problems.invalid(requestId, detail, Problems.pointer(detail, "#/metrics_url")))
          case Some(url) =>
            MetricsUrl.accept(url) match
              case Some(accepted) => Right(Some(accepted))
              case None =>
                Left(Problems.invalid(requestId, Problems.MetricsUrl, Problems.pointer(Problems.MetricsUrl, "#/metrics_url")))
      case Some(_) =>
        val detail = "update_mask must be empty, *, or metrics_url."
        Left(Problems.invalid(requestId, detail, Problems.field(detail, "update_mask")))

  private def forceOf(raw: Option[String], requestId: String): Either[Response, Boolean] =
    raw match
      case None          => Right(false)
      case Some("true")  => Right(true)
      case Some("false") => Right(false)
      case Some(_) =>
        val detail = "force must be true or false."
        Left(Problems.invalid(requestId, detail, Problems.field(detail, "force")))

  private def bounds(query: Map[String, String], requestId: String): Either[Response, Window] =
    val metric = query.get("metric")
    readBound(query.get("interval_start"), "interval_start", requestId).flatMap { start =>
      readBound(query.get("interval_end"), "interval_end", requestId).map { end =>
        (start, end)
      }
    } match
      case Left(problem) => Left(problem)
      case Right((start, end)) =>
        (start, end) match
          case (Some(opened), Some(closed)) if !closed.isAfter(opened) && closed != opened =>
            val detail = "interval_end must be later than interval_start."
            Left(Problems.invalid(requestId, detail, Problems.field(detail, "interval_end")))
          case _ => Right(Window(metric, start, end))

  private def readBound(raw: Option[String], name: String, requestId: String): Either[Response, Option[Instant]] =
    raw match
      case None => Right(None)
      case Some(text) =>
        TimeText.read(text) match
          case Some(instant) => Right(Some(instant))
          case None =>
            val detail = s"$name must be an RFC 3339 timestamp."
            Left(Problems.invalid(requestId, detail, Problems.field(detail, name)))

  private def sampleFingerprint(hub: String, sensor: String, window: Window): String =
    val metric = window.metric.getOrElse("")
    val start = window.start.map(TimeText.write).getOrElse("")
    val end = window.end.map(TimeText.write).getOrElse("")
    s"samples\u001f$hub\u001f$sensor\u001f$metric\u001f$start\u001f$end"

  private def parseSampleKey(raw: Option[String]): Option[Option[SampleKey]] =
    raw match
      case None => Some(None)
      case Some(value) =>
        value.split("\u001f", -1) match
          case Array(time, metric, id) => TimeText.read(time).map(instant => Some(SampleKey(instant, metric, id)))
          case _                        => None

  private def parseScrapeKey(raw: Option[String]): Option[Option[ScrapeKey]] =
    raw match
      case None => Some(None)
      case Some(value) =>
        value.split("\u001f", -1) match
          case Array(time, id) => TimeText.read(time).map(instant => Some(ScrapeKey(instant, id)))
          case _               => None

  private def pageRequest(query: Map[String, String], requestId: String): Either[Response, Page] =
    pageSize(query.get("page_size"), requestId).map(size => Page(size, query.get("page_token")))

  private def pageSize(raw: Option[String], requestId: String): Either[Response, Int] =
    raw match
      case None => Right(50)
      case Some(text) if text.forall(_.isDigit) && text.nonEmpty =>
        val parsed =
          try text.toInt
          catch case _: NumberFormatException => 1000
        if parsed == 0 then Right(50) else if parsed > 1000 then Right(1000) else Right(parsed)
      case Some(_) =>
        Left(Problems.invalid(requestId, Problems.PageSize, Problems.field(Problems.PageSize, "page_size")))

  private def queryMap(
      request: Request,
      allowed: Set[String],
      requestId: String
  ): Either[Response, Map[String, String]] =
    pairs(request.query, requestId).flatMap { parsed =>
      val names = parsed.map(_._1)
      if names.distinct.size != names.size then
        val detail = "A query parameter is repeated."
        Left(Problems.invalid(requestId, detail, Problems.field(detail, names.diff(names.distinct).headOption.getOrElse("query"))))
      else
        names.find(name => !allowed.contains(name)) match
          case Some(name) =>
            val detail = s"Unknown query parameter $name."
            Left(Problems.invalid(requestId, detail, Problems.field(detail, name)))
          case None => Right(parsed.toMap)
    }

  private def pairs(raw: Option[String], requestId: String): Either[Response, Vector[(String, String)]] =
    raw match
      case None | Some("") => Right(Vector.empty)
      case Some(text) =>
        val decoded = text.split("&", -1).toVector.map(decodePair)
        if decoded.exists(_.isEmpty) then
          val detail = "A query parameter is not valid."
          Left(Problems.invalid(requestId, detail, Vector.empty))
        else Right(decoded.flatten)

  private def decodePair(raw: String): Option[(String, String)] =
    val cut = raw.indexOf('=')
    val (name, value) = if cut < 0 then (raw, "") else (raw.substring(0, cut), raw.substring(cut + 1))
    decodeComponent(name).flatMap(decodedName => decodeComponent(value).map(decodedValue => (decodedName, decodedValue)))

  private def decodeComponent(raw: String): Option[String] =
    val out = new java.io.ByteArrayOutputStream
    var index = 0
    var valid = true
    while index < raw.length && valid do
      val char = raw.charAt(index)
      if char == '%' then
        if index + 2 >= raw.length then valid = false
        else
          val hex = raw.substring(index + 1, index + 3)
          try
            out.write(Integer.parseInt(hex, 16))
            index += 3
          catch case _: NumberFormatException => valid = false
      else
        out.write(String.valueOf(char).getBytes(StandardCharsets.UTF_8))
        index += 1
    if valid then Some(out.toString(StandardCharsets.UTF_8)) else None

  private def jsonBody(
      request: Request,
      requestId: String,
      emptyObject: Boolean
  ): Either[Response, Seq[(String, JSONValue)]] =
    val bytes = request.content.toContentBytes
    if bytes.isEmpty && emptyObject then Right(Seq.empty)
    else if bytes.length > 4096 then Left(Problems.payload(requestId))
    else if !jsonContent(request) then Left(Problems.media(requestId))
    else
      utf8(bytes) match
        case None =>
          val detail = "The request body must be valid UTF-8."
          Left(Problems.invalid(requestId, detail, Vector.empty))
        case Some(text) =>
          try
            JSON.parse(text) match
              case JSONObject(fields) => Right(fields)
              case _ =>
                val detail = "The request body must be a JSON object."
                Left(Problems.invalid(requestId, detail, Vector.empty))
          catch
            case _: JSONParseException =>
              val detail = "The request body is not valid JSON."
              Left(Problems.invalid(requestId, detail, Vector.empty))

  private def scrapeBody(request: Request, requestId: String): Either[Response, Unit] =
    jsonBody(request, requestId, true).flatMap { fields =>
      if fields.nonEmpty then
        val detail = "The scrape body must be an empty object."
        Left(Problems.invalid(requestId, detail, Vector.empty))
      else Right(())
    }

  private def unknown(fields: Seq[(String, JSONValue)], allowed: Set[String], requestId: String): Option[Response] =
    fields.map(_._1).find(name => !allowed.contains(name)).map { name =>
      val detail = "Unknown field."
      Problems.invalid(requestId, detail, Problems.pointer(detail, s"#/$name"))
    }

  private def stringField(fields: Seq[(String, JSONValue)], name: String): Option[String] =
    fields.collectFirst { case (key, JSONString(value)) if key == name => value }

  private def jsonContent(request: Request): Boolean =
    val raw = request.header("Content-Type").orElse(request.contentType.map(wvlet.uni.http.ContentType.value))
    raw match
      case None => false
      case Some(header) =>
        val parts = header.split(";").map(_.trim.toLowerCase).toVector
        parts.headOption.contains("application/json") &&
          (parts.length == 1 || (parts.length == 2 && parts(1) == "charset=utf-8"))

  private def utf8(bytes: Array[Byte]): Option[String] =
    val decoder = StandardCharsets.UTF_8.newDecoder()
    decoder.onMalformedInput(CodingErrorAction.REPORT)
    decoder.onUnmappableCharacter(CodingErrorAction.REPORT)
    try Some(decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString)
    catch case _: CharacterCodingException => None

  private def sha256(bytes: Array[Byte]): Array[Byte] =
    MessageDigest.getInstance("SHA-256").digest(bytes)

  private def httpPath(uriPath: String): String =
    val stripped =
      if uriPath.contains("://") then
        val rest = uriPath.drop(uriPath.indexOf("://") + 3)
        val slash = rest.indexOf('/')
        if slash < 0 then "/" else rest.substring(slash)
      else uriPath
    stripped.replace("%3A", ":").replace("%3a", ":")

  private def matchPath(path: String): Option[Target] =
    if path == "/v1/hubs" then Some(Target.Hubs)
    else if path.startsWith("/v1/hubs/") then
      val rest = path.substring("/v1/hubs/".length)
      if rest.endsWith(":scrape") && !rest.dropRight(":scrape".length).contains("/") && rest != ":scrape" then
        Some(Target.Scrape(rest.dropRight(":scrape".length)))
      else
        rest.split("/", -1).toSeq match
          case Seq(hub) if hub.nonEmpty                         => Some(Target.Hub(hub))
          case Seq(hub, "sensors") if hub.nonEmpty              => Some(Target.Sensors(hub))
          case Seq(hub, "sensors", sensor) if hub.nonEmpty && sensor.nonEmpty =>
            Some(Target.Sensor(hub, sensor))
          case Seq(hub, "sensors", sensor, "samples") if hub.nonEmpty && sensor.nonEmpty =>
            Some(Target.Samples(hub, sensor))
          case Seq(hub, "sensors", sensor, "samples", sample)
              if hub.nonEmpty && sensor.nonEmpty && sample.nonEmpty =>
            Some(Target.Sample(hub, sensor, sample))
          case Seq(hub, "scrapes") if hub.nonEmpty => Some(Target.Scrapes(hub))
          case Seq(hub, "scrapes", scrape) if hub.nonEmpty && scrape.nonEmpty =>
            Some(Target.OneScrape(hub, scrape))
          case _ => None
    else None

  private def permitted(target: Target, method: HttpMethod): Boolean =
    allow(target).split(", ").contains(method.name)

  private def allow(target: Target): String =
    target match
      case Target.Hubs       => "GET, POST"
      case Target.Hub(_)     => "GET, PATCH, DELETE"
      case Target.Scrape(_)  => "POST"
      case _                 => "GET"

  private def requestIdOf(request: Request): String =
    request.header("X-Request-Id") match
      case Some(value) if IdPattern.isRequestId(value) => value
      case _                                            => ids.requestId()

  private def cacheOf(outcome: Outcome): String =
    val problem = outcome.response.header("Content-Type").exists(_.startsWith("application/problem+json"))
    if problem then "no-store"
    else
      outcome.target match
        case Some(Target.Sample(_, _, _)) if outcome.response.statusCode == 200 =>
          "private, max-age=31536000, immutable"
        case _ => "no-store"

  private def stamp(response: Response, requestId: String, cache: String): Response =
    response.setHeader("X-Request-Id", requestId).setHeader("Cache-Control", cache)

  private def awaitReady(server: HttpServer): Unit =
    val latch = new CountDownLatch(1)
    server.whenReady.run(_ => latch.countDown())
    if !latch.await(10, TimeUnit.SECONDS) then
      server.stop()
      throw IllegalStateException("The server did not bind.")

  private final case class Outcome(target: Option[Target], response: Response)
  private final case class Page(size: Int, token: Option[String])
  private final case class Window(metric: Option[String], start: Option[Instant], end: Option[Instant])
end PlatformServer

enum Target:
  case Hubs
  case Hub(id: String)
  case Scrape(id: String)
  case Sensors(hub: String)
  case Sensor(hub: String, sensor: String)
  case Samples(hub: String, sensor: String)
  case Sample(hub: String, sensor: String, sample: String)
  case Scrapes(hub: String)
  case OneScrape(hub: String, scrape: String)
