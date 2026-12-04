package com.worxbend.chillmate.platform.domain

import java.time.Instant

final case class ScrapeKey(startedAt: Instant, scrapeId: ResourceId)
