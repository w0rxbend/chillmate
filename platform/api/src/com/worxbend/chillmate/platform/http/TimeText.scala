package com.worxbend.chillmate.platform.http

import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

object TimeText:
  private val formatter = DateTimeFormatter.ISO_INSTANT

  def write(instant: Instant): String = formatter.format(instant)

  /** None for text that is not RFC 3339, and for a leap second. */
  def read(raw: String): Option[Instant] =
    try
      val parsed = OffsetDateTime.parse(raw)
      if parsed.getSecond == 60 then None else Some(parsed.toInstant)
    catch case _: DateTimeParseException => None
