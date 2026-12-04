package com.worxbend.chillmate.platform.http

import com.worxbend.chillmate.platform.domain.HubId
import com.worxbend.chillmate.platform.domain.ResourceId
import com.worxbend.chillmate.platform.domain.SensorId

/** A route whose path ids all matched their patterns. */
enum Target:
  case Hubs
  case Hub(id: HubId)
  case Scrape(id: HubId)
  case Sensors(hub: HubId)
  case Sensor(hub: HubId, sensor: SensorId)
  case Samples(hub: HubId, sensor: SensorId)
  case Sample(hub: HubId, sensor: SensorId, sample: ResourceId)
  case Scrapes(hub: HubId)
  case OneScrape(hub: HubId, scrape: ResourceId)
