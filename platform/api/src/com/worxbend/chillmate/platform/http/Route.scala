package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.domain.HubId
import com.worxbend.chillmate.platform.domain.ResourceId
import com.worxbend.chillmate.platform.domain.SensorId

import scala.annotation.tailrec
import wvlet.uni.http.HttpMethod

/** A matched path shape with its raw ids. The methods it allows are known before the ids are checked. */
enum Route:
  case Hubs
  case Hub(id: String)
  case Scrape(id: String)
  case Sensors(hub: String)
  case Sensor(hub: String, sensor: String)
  case Samples(hub: String, sensor: String)
  case Sample(hub: String, sensor: String, sample: String)
  case Scrapes(hub: String)
  case OneScrape(hub: String, scrape: String)

  def allowed: Vector[HttpMethod] = binding.allowed

  /** The Allow header text. */
  def allow: String = binding.allow

  def isAllowed(method: HttpMethod): Boolean = binding.isAllowed(method)

  /** Left names the first path id, from left to right, that does not match its pattern. */
  def target: Either[String, Target] = plan.validate()

  /** Checks method allowance before validating path ids, returning a method-bound endpoint. */
  private[http] def resolve(method: HttpMethod): RouteResolution = plan.resolve(method)

  private def binding: Route.Binding[? <: Target] =
    this match
      case Route.Hubs            => Route.HubsBinding
      case Route.Hub(_)          => Route.HubBinding
      case Route.Scrape(_)       => Route.ScrapeBinding
      case Route.Sensors(_)      => Route.SensorsBinding
      case Route.Sensor(_, _)    => Route.SensorBinding
      case Route.Samples(_, _)   => Route.SamplesBinding
      case Route.Sample(_, _, _) => Route.SampleBinding
      case Route.Scrapes(_)      => Route.ScrapesBinding
      case Route.OneScrape(_, _) => Route.OneScrapeBinding

  private def plan: Route.Plan[? <: Target] =
    this match
      case Route.Hubs       => Route.Plan(Route.HubsBinding, () => Right(Target.Hubs))
      case Route.Hub(id)    => Route.Plan(Route.HubBinding, () => Route.hubId(id).map(Target.Hub(_)))
      case Route.Scrape(id) => Route.Plan(Route.ScrapeBinding, () => Route.hubId(id).map(Target.Scrape(_)))
      case Route.Sensors(hub) =>
        Route.Plan(Route.SensorsBinding, () => Route.hubId(hub).map(Target.Sensors(_)))
      case Route.Sensor(hub, sensor) =>
        Route.Plan(Route.SensorBinding, () => Route.hubSensorIds(hub, sensor).map((h, s) => Target.Sensor(h, s)))
      case Route.Samples(hub, sensor) =>
        Route.Plan(Route.SamplesBinding, () => Route.hubSensorIds(hub, sensor).map((h, s) => Target.Samples(h, s)))
      case Route.Sample(hub, sensor, sample) =>
        Route.Plan(
          Route.SampleBinding,
          () => Route.hubSensorSampleIds(hub, sensor, sample).map((h, s, id) => Target.Sample(h, s, id)),
        )
      case Route.Scrapes(hub) =>
        Route.Plan(Route.ScrapesBinding, () => Route.hubId(hub).map(Target.Scrapes(_)))
      case Route.OneScrape(hub, scrape) =>
        Route.Plan(
          Route.OneScrapeBinding,
          () => Route.hubResourceIds(hub, scrape, "scrape").map((h, id) => Target.OneScrape(h, id)),
        )

object Route:
  private val HubsPath = "/v1/hubs"
  private val HubPrefix = "/v1/hubs/"
  private val ScrapeSuffix = ":scrape"
  private val SensorsSegment = "sensors"
  private val SamplesSegment = "samples"
  private val ScrapesSegment = "scrapes"
  private val HttpScheme = "http://"
  private val HttpsScheme = "https://"

  private final case class Binding[T <: Target](handlers: Vector[(HttpMethod, T => Endpoint)]):
    val allowed: Vector[HttpMethod] = handlers.map(_._1)
    val allow: String = allowed.map(_.name).mkString(", ")

    def isAllowed(method: HttpMethod): Boolean = allowed.contains(method)

    def resolve(method: HttpMethod, validate: => Either[String, T]): RouteResolution =
      handlers.collectFirst { case (allowedMethod, build) if allowedMethod == method => build } match
        case None => RouteResolution.MethodNotAllowed(allow)
        case Some(build) =>
          validate match
            case Left(name)      => RouteResolution.InvalidPathId(name)
            case Right(resolved) => RouteResolution.Matched(build(resolved))

  private final case class Plan[T <: Target](binding: Binding[T], validate: () => Either[String, T]):
    def resolve(method: HttpMethod): RouteResolution = binding.resolve(method, validate())

  private val HubsBinding: Binding[Target.Hubs.type] = Binding(
    Vector(
      HttpMethod.GET -> (_ => Endpoint.ListHubs),
      HttpMethod.POST -> (_ => Endpoint.CreateHub),
    )
  )
  private val HubBinding: Binding[Target.Hub] = Binding(
    Vector(
      HttpMethod.GET -> (target => Endpoint.GetHub(target.id)),
      HttpMethod.PATCH -> (target => Endpoint.PatchHub(target.id)),
      HttpMethod.DELETE -> (target => Endpoint.DeleteHub(target.id)),
    )
  )
  private val ScrapeBinding: Binding[Target.Scrape] = Binding(
    Vector(HttpMethod.POST -> (target => Endpoint.ScrapeHub(target.id)))
  )
  private val SensorsBinding: Binding[Target.Sensors] = Binding(
    Vector(HttpMethod.GET -> (target => Endpoint.ListSensors(target.hub)))
  )
  private val SensorBinding: Binding[Target.Sensor] = Binding(
    Vector(HttpMethod.GET -> (target => Endpoint.GetSensor(target.hub, target.sensor)))
  )
  private val SamplesBinding: Binding[Target.Samples] = Binding(
    Vector(HttpMethod.GET -> (target => Endpoint.ListSamples(target.hub, target.sensor)))
  )
  private val SampleBinding: Binding[Target.Sample] = Binding(
    Vector(HttpMethod.GET -> (target => Endpoint.GetSample(target.hub, target.sensor, target.sample)))
  )
  private val ScrapesBinding: Binding[Target.Scrapes] = Binding(
    Vector(HttpMethod.GET -> (target => Endpoint.ListScrapes(target.hub)))
  )
  private val OneScrapeBinding: Binding[Target.OneScrape] = Binding(
    Vector(HttpMethod.GET -> (target => Endpoint.GetScrape(target.hub, target.scrape)))
  )

  /** The route for a request path, or None when the path is outside the API. */
  def of(uriPath: String): Option[Route] =
    val path = normalizePath(uriPath)
    if path == HubsPath then Some(Route.Hubs)
    else if path.startsWith(HubPrefix) then underHub(path.substring(HubPrefix.length))
    else None

  /** Drops a leading http(s) scheme and authority per RFC 3986, and decodes escaped colons so :scrape matches. */
  private[http] def normalizePath(uriPath: String): String =
    val stripped =
      if hasHttpScheme(uriPath) then extractAbsolutePath(uriPath.substring(uriPath.indexOf("://") + 3))
      else uriPath
    stripped.replace("%3A", ":").replace("%3a", ":")

  private def extractAbsolutePath(rest: String): String =
    val start = firstAuthorityDelimiter(rest, 0)
    if start < rest.length && rest.charAt(start) == '/' then
      rest.substring(start, firstQueryOrFragment(rest, start + 1))
    else "/"

  @tailrec
  private def firstAuthorityDelimiter(text: String, index: Int): Int =
    if index >= text.length then text.length
    else
      text.charAt(index) match
        case '/' | '?' | '#' => index
        case _               => firstAuthorityDelimiter(text, index + 1)

  @tailrec
  private def firstQueryOrFragment(text: String, index: Int): Int =
    if index >= text.length then text.length
    else
      text.charAt(index) match
        case '?' | '#' => index
        case _         => firstQueryOrFragment(text, index + 1)

  private def hasHttpScheme(uriPath: String): Boolean =
    uriPath.regionMatches(true, 0, HttpScheme, 0, HttpScheme.length) ||
      uriPath.regionMatches(true, 0, HttpsScheme, 0, HttpsScheme.length)

  private def underHub(rest: String): Option[Route] =
    if rest == ScrapeSuffix then None
    else if rest.endsWith(ScrapeSuffix) && !rest.contains("/") then
      Some(Route.Scrape(rest.dropRight(ScrapeSuffix.length)))
    else
      val segments = rest.split("/", -1).toSeq
      if segments.exists(_.isEmpty) then None else bySegments(segments)

  private def bySegments(segments: Seq[String]): Option[Route] =
    segments match
      case Seq(hub)                                                 => Some(Route.Hub(hub))
      case Seq(hub, SensorsSegment)                                 => Some(Route.Sensors(hub))
      case Seq(hub, SensorsSegment, sensor)                         => Some(Route.Sensor(hub, sensor))
      case Seq(hub, SensorsSegment, sensor, SamplesSegment)         => Some(Route.Samples(hub, sensor))
      case Seq(hub, SensorsSegment, sensor, SamplesSegment, sample) => Some(Route.Sample(hub, sensor, sample))
      case Seq(hub, ScrapesSegment)                                 => Some(Route.Scrapes(hub))
      case Seq(hub, ScrapesSegment, scrape)                         => Some(Route.OneScrape(hub, scrape))
      case _                                                        => None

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
