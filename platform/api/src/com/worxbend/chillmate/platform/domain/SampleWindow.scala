package com.worxbend.chillmate.platform.domain

import java.time.Instant

/** Optional metric filter and half-open time range [start, end). */
final case class SampleWindow(metric: Option[String], start: Option[Instant], end: Option[Instant]):
  require(metric != null && metric.forall(_ != null), "SampleWindow metric must not be null or contain null.")
  require(start != null && start.forall(_ != null), "SampleWindow start must not be null or contain null.")
  require(end != null && end.forall(_ != null), "SampleWindow end must not be null or contain null.")
  require(
    (start, end) match
      case (Some(opened), Some(closed)) => !closed.isBefore(opened)
      case _                            => true,
    s"SampleWindow end ($end) must not be before start ($start).",
  )
