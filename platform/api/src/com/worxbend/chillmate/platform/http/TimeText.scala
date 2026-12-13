package com.worxbend.chillmate.platform.http

import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

object TimeText:
  private val formatter = DateTimeFormatter.ISO_INSTANT
  private val rfc3339 = """^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?(?:Z|[+-]\d{2}:\d{2})$""".r

  def write(instant: Instant): String = formatter.format(instant)

  /** None for text that does not match strict RFC 3339 (uppercase T and Z, no leap second). */
  def read(raw: String): Option[Instant] =
    if raw != null && rfc3339.matches(raw) then
      try Some(OffsetDateTime.parse(raw).toInstant)
      catch case _: DateTimeParseException => None
    else None
