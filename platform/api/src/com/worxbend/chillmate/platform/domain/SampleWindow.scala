package com.worxbend.chillmate.platform.domain

import java.time.Instant

/** Optional metric filter and half-open time range [start, end). */
final case class SampleWindow(metric: Option[String], start: Option[Instant], end: Option[Instant]):
  require(
    (start, end) match
      case (Some(opened), Some(closed)) => !closed.isBefore(opened)
      case _                            => true,
    s"SampleWindow end ($end) must not be before start ($start).",
  )
