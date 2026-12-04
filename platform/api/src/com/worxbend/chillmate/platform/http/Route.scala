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

  def isAllowed(method: HttpMethod): Boolean = allowed.exists(_.name == method.name)

  /** Left names the first path id, from left to right, that does not match its pattern. */
  def target: Either[String, Target] =
    this match
      case Route.Hubs       => Right(Target.Hubs)
      case Route.Hub(id)    => Route.hubId(id).map(Target.Hub(_))
      case Route.Scrape(id) => Route.hubId(id).map(Target.Scrape(_))
      case Route.Sensors(hub) => Route.hubId(hub).map(Target.Sensors(_))
      case Route.Sensor(hub, sensor) =>
        for hubId <- Route.hubId(hub); sensorId <- Route.sensorId(sensor) yield Target.Sensor(hubId, sensorId)
      case Route.Samples(hub, sensor) =>
        for hubId <- Route.hubId(hub); sensorId <- Route.sensorId(sensor) yield Target.Samples(hubId, sensorId)
      case Route.Sample(hub, sensor, sample) =>
        for
          hubId <- Route.hubId(hub)
          sensorId <- Route.sensorId(sensor)
          sampleId <- Route.resourceId(sample, "sample")
        yield Target.Sample(hubId, sensorId, sampleId)
      case Route.Scrapes(hub) => Route.hubId(hub).map(Target.Scrapes(_))
      case Route.OneScrape(hub, scrape) =>
        for
          hubId <- Route.hubId(hub)
          scrapeId <- Route.resourceId(scrape, "scrape")
        yield Target.OneScrape(hubId, scrapeId)

object Route:
  private val HubsPath = "/v1/hubs"
  private val HubPrefix = "/v1/hubs/"
  private val ScrapeSuffix = ":scrape"

  /** The route for a request path, or None when the path is outside the API. */
  def of(uriPath: String): Option[Route] =
    val path = httpPath(uriPath)
    if path == HubsPath then Some(Route.Hubs)
    else if path.startsWith(HubPrefix) then underHub(path.substring(HubPrefix.length))
    else None

  /** Drops a scheme and authority when present, and decodes an escaped colon so :scrape matches. */
  private def httpPath(uriPath: String): String =
    val stripped =
      if uriPath.contains("://") then
        val rest = uriPath.drop(uriPath.indexOf("://") + 3)
        val slash = rest.indexOf('/')
        if slash < 0 then "/" else rest.substring(slash)
      else uriPath
    stripped.replace("%3A", ":").replace("%3a", ":")

  private def underHub(rest: String): Option[Route] =
    val hub = rest.dropRight(ScrapeSuffix.length)
    if rest.endsWith(ScrapeSuffix) && !hub.contains("/") && hub.nonEmpty then Some(Route.Scrape(hub))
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

  private def hubId(raw: String): Either[String, HubId] = HubId.from(raw).toRight("hub")

  private def sensorId(raw: String): Either[String, SensorId] = SensorId.from(raw).toRight("sensor")

  private def resourceId(raw: String, name: String): Either[String, ResourceId] = ResourceId.from(raw).toRight(name)
