package com.worxbend.chillmate.platform.domain

final case class SampleQuery(
    hubId: HubId,
    sensorId: SensorId,
    window: SampleWindow,
    after: Option[SampleKey],
    limit: Int,
)
