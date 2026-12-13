package com.worxbend.chillmate.platform.domain

final case class SampleQuery(
    hubId: HubId,
    sensorId: SensorId,
    window: SampleWindow,
    after: Option[SampleKey],
    limit: Int,
):
  require(limit > 0, s"SampleQuery limit must be positive, got $limit.")
