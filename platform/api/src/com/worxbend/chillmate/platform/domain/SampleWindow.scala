package com.worxbend.chillmate.platform.domain

import java.time.Instant

/** Optional metric filter and half-open time range [start, end). */
final case class SampleWindow(metric: Option[String], start: Option[Instant], end: Option[Instant])
