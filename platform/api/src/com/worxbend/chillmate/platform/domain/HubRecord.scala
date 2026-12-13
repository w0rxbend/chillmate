package com.worxbend.chillmate.platform.domain

import java.time.Instant

final case class HubRecord(id: HubId, metricsUrl: String, createTime: Instant, updateTime: Instant):
  require(MetricsUrl.accept(metricsUrl).isDefined, "Invalid MetricsUrl.")
  require(createTime != null && updateTime != null, "HubRecord timestamps must not be null.")
