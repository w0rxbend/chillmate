package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.domain.HubId
import com.worxbend.chillmate.platform.domain.ResourceId
import com.worxbend.chillmate.platform.domain.SensorId

/** A method-bound, path-validated API endpoint ready for dispatch. */
private[http] enum Endpoint:
  case ListHubs
  case CreateHub
  case GetHub(id: HubId)
  case PatchHub(id: HubId)
  case DeleteHub(id: HubId)
  case ScrapeHub(id: HubId)
  case ListSensors(hub: HubId)
  case GetSensor(hub: HubId, sensor: SensorId)
  case ListSamples(hub: HubId, sensor: SensorId)
  case GetSample(hub: HubId, sensor: SensorId, sample: ResourceId)
  case ListScrapes(hub: HubId)
  case GetScrape(hub: HubId, scrape: ResourceId)

/** Result of resolving a matched route against a request's HTTP method and path identifiers. */
private[http] enum RouteResolution:
  case MethodNotAllowed(allow: String)
  case InvalidPathId(name: String)
  case Matched(endpoint: Endpoint)
