package com.worxbend.chillmate.platform.domain

import java.time.Instant

final case class SampleRecord(
    hubId: HubId,
    sensorId: SensorId,
    sampleId: ResourceId,
    metric: String,
    value: Double,
    observedAt: Instant,
    scrapeId: ResourceId,
):
  require(value.isFinite, "Sample value must be finite.")
  require(observedAt != null, "SampleRecord observedAt must not be null.")
