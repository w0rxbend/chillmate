package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.domain.HubId
import com.worxbend.chillmate.platform.domain.ResourceId
import com.worxbend.chillmate.platform.domain.SensorId

import wvlet.uni.http.HttpMethod

/** A matched path shape with its raw ids. The methods it allows are known before the ids are checked. */
enum Route(val allowed: Vector[HttpMethod]):
  case Hubs extends Route(Vector(HttpMethod.GET, HttpMethod.POST))
  case Hub(id: String) extends Route(Vector(HttpMethod.GET, HttpMethod.PATCH, HttpMethod.DELETE))
  case Scrape(id: String) extends Route(Vector(HttpMethod.POST))
  case Sensors(hub: String) extends Route(Vector(HttpMethod.GET))
  case Sensor(hub: String, sensor: String) extends Route(Vector(HttpMethod.GET))
  case Samples(hub: String, sensor: String) extends Route(Vector(HttpMethod.GET))
  case Sample(hub: String, sensor: String, sample: String) extends Route(Vector(HttpMethod.GET))
  case Scrapes(hub: String) extends Route(Vector(HttpMethod.GET))
  case OneScrape(hub: String, scrape: String) extends Route(Vector(HttpMethod.GET))

  /** The Allow header text. */
  def allow: String = allowed.map(_.name).mkString(", ")

  def isAllowed(method: HttpMethod): Boolean = allowed.contains(method)

  /** Left names the first path id, from left to right, that does not match its pattern. */
  def target: Either[String, Target] =
    this match
      case Route.Hubs                 => Right(Target.Hubs)
      case Route.Hub(id)              => Route.hubId(id).map(Target.Hub(_))
      case Route.Scrape(id)           => Route.hubId(id).map(Target.Scrape(_))
      case Route.Sensors(hub)         => Route.hubId(hub).map(Target.Sensors(_))
      case Route.Sensor(hub, sensor)  => Route.hubSensorIds(hub, sensor).map((h, s) => Target.Sensor(h, s))
      case Route.Samples(hub, sensor) => Route.hubSensorIds(hub, sensor).map((h, s) => Target.Samples(h, s))
      case Route.Sample(hub, sensor, sample) =>
        Route.hubSensorSampleIds(hub, sensor, sample).map((h, s, id) => Target.Sample(h, s, id))
      case Route.Scrapes(hub) => Route.hubId(hub).map(Target.Scrapes(_))
      case Route.OneScrape(hub, scrape) =>
        Route.hubResourceIds(hub, scrape, "scrape").map((h, id) => Target.OneScrape(h, id))

  /** Checks method allowance before validating path ids, returning a method-bound endpoint. */
  private[http] def resolve(method: HttpMethod): RouteResolution =
    if !isAllowed(method) then RouteResolution.MethodNotAllowed(allow)
    else
      target match
        case Left(name) => RouteResolution.InvalidPathId(name)
        case Right(resolved) =>
          Route.endpointFor(resolved, method) match
            case Some(endpoint) => RouteResolution.Matched(endpoint)
            case None           => RouteResolution.MethodNotAllowed(allow)

object Route:
  private val HubsPath = "/v1/hubs"
  private val HubPrefix = "/v1/hubs/"
  private val ScrapeSuffix = ":scrape"
  private val HttpScheme = "http://"
  private val HttpsScheme = "https://"

  /** The route for a request path, or None when the path is outside the API. */
  def of(uriPath: String): Option[Route] =
    val path = httpPath(uriPath)
    if path == HubsPath then Some(Route.Hubs)
    else if path.startsWith(HubPrefix) then underHub(path.substring(HubPrefix.length))
    else None

  /** Drops a leading http(s) scheme and authority when present, and decodes an escaped colon so :scrape matches. */
  private def httpPath(uriPath: String): String =
    val stripped =
      if hasHttpScheme(uriPath) then
        val rest = uriPath.drop(uriPath.indexOf("://") + 3)
        val slash = rest.indexOf('/')
        if slash < 0 then "/" else rest.substring(slash)
      else uriPath
    stripped.replace("%3A", ":").replace("%3a", ":")

  private def hasHttpScheme(uriPath: String): Boolean =
    uriPath.regionMatches(true, 0, HttpScheme, 0, HttpScheme.length) ||
      uriPath.regionMatches(true, 0, HttpsScheme, 0, HttpsScheme.length)

  private def underHub(rest: String): Option[Route] =
    if rest == ScrapeSuffix then None
    else
      val hub = rest.dropRight(ScrapeSuffix.length)
      if rest.endsWith(ScrapeSuffix) && !hub.contains("/") then Some(Route.Scrape(hub))
      else
        val segments = rest.split("/", -1).toSeq
        if segments.exists(_.isEmpty) then None else bySegments(segments)

  private def bySegments(segments: Seq[String]): Option[Route] =
    segments match
      case Seq(hub)                                       => Some(Route.Hub(hub))
      case Seq(hub, "sensors")                            => Some(Route.Sensors(hub))
      case Seq(hub, "sensors", sensor)                    => Some(Route.Sensor(hub, sensor))
      case Seq(hub, "sensors", sensor, "samples")         => Some(Route.Samples(hub, sensor))
      case Seq(hub, "sensors", sensor, "samples", sample) => Some(Route.Sample(hub, sensor, sample))
      case Seq(hub, "scrapes")                            => Some(Route.Scrapes(hub))
      case Seq(hub, "scrapes", scrape)                    => Some(Route.OneScrape(hub, scrape))
      case _                                              => None

  private def endpointFor(target: Target, method: HttpMethod): Option[Endpoint] =
    (target, method) match
      case (Target.Hubs, HttpMethod.GET)                 => Some(Endpoint.ListHubs)
      case (Target.Hubs, HttpMethod.POST)                => Some(Endpoint.CreateHub)
      case (Target.Hub(id), HttpMethod.GET)              => Some(Endpoint.GetHub(id))
      case (Target.Hub(id), HttpMethod.PATCH)            => Some(Endpoint.PatchHub(id))
      case (Target.Hub(id), HttpMethod.DELETE)           => Some(Endpoint.DeleteHub(id))
      case (Target.Scrape(id), HttpMethod.POST)          => Some(Endpoint.ScrapeHub(id))
      case (Target.Sensors(hub), HttpMethod.GET)         => Some(Endpoint.ListSensors(hub))
      case (Target.Sensor(hub, sensor), HttpMethod.GET)  => Some(Endpoint.GetSensor(hub, sensor))
      case (Target.Samples(hub, sensor), HttpMethod.GET) => Some(Endpoint.ListSamples(hub, sensor))
      case (Target.Sample(hub, sensor, sample), HttpMethod.GET) =>
        Some(Endpoint.GetSample(hub, sensor, sample))
      case (Target.Scrapes(hub), HttpMethod.GET)           => Some(Endpoint.ListScrapes(hub))
      case (Target.OneScrape(hub, scrape), HttpMethod.GET) => Some(Endpoint.GetScrape(hub, scrape))
      case _                                               => None

  private def hubId(raw: String): Either[String, HubId] = HubId.from(raw).toRight("hub")

  private def sensorId(raw: String): Either[String, SensorId] = SensorId.from(raw).toRight("sensor")

  private def resourceId(raw: String, name: String): Either[String, ResourceId] = ResourceId.from(raw).toRight(name)

  private def hubSensorIds(hub: String, sensor: String): Either[String, (HubId, SensorId)] =
    for
      validHub <- hubId(hub)
      validSensor <- sensorId(sensor)
    yield (validHub, validSensor)

  private def hubSensorSampleIds(
      hub: String,
      sensor: String,
      sample: String,
  ): Either[String, (HubId, SensorId, ResourceId)] =
    for
      (validHub, validSensor) <- hubSensorIds(hub, sensor)
      validSample <- resourceId(sample, "sample")
    yield (validHub, validSensor, validSample)

  private def hubResourceIds(hub: String, resource: String, name: String): Either[String, (HubId, ResourceId)] =
    for
      validHub <- hubId(hub)
      validResource <- resourceId(resource, name)
    yield (validHub, validResource)
