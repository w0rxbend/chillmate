package com.worxbend.chillmate.platform.domain

import java.time.Instant

final case class SampleKey(observedAt: Instant, metric: String, sampleId: ResourceId)
