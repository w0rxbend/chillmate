package com.worxbend.chillmate.platform.android.core

import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

/** RFC 3339 timestamps on the wire, epoch milliseconds inside the app. */
object Instants:
  /** Accepts Z or a numeric offset. A leap second or a missing offset is None. */
  def millis(rfc3339: String): Option[Long] =
    if rfc3339 == null then None
    else
      try Some(OffsetDateTime.parse(rfc3339).toInstant.toEpochMilli)
      catch case _: DateTimeParseException => None

  /** UTC with a Z, as interval_start and interval_end take it. */
  def stamp(millis: Long): String = Instant.ofEpochMilli(millis).toString
