package com.worxbend.chillmate.platform.domain

/** Why a scrape failed. The code and the detail are the stored and wire text. */
enum ScrapeFailure(val code: String, val detail: String):
  case UpstreamUnavailable extends ScrapeFailure("UPSTREAM_UNAVAILABLE", "The hub could not be reached.")
  case UpstreamStatus extends ScrapeFailure("UPSTREAM_STATUS", "The hub returned an HTTP status other than 200.")
  case ExpositionInvalid extends ScrapeFailure("EXPOSITION_INVALID", "The metrics exposition was rejected.")
  case SensorConflict
      extends ScrapeFailure("SENSOR_CONFLICT", "A sensor id on this hub is already stored with a different MAC.")

object ScrapeFailure:
  def fromCode(code: String): Option[ScrapeFailure] = values.find(_.code == code)
