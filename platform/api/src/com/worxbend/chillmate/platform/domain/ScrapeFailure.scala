package com.worxbend.chillmate.platform.domain

/** Why a scrape failed. The code and the detail are the stored and wire text. */
enum ScrapeFailure(val code: String, val detail: String):
  case UpstreamUnavailable extends ScrapeFailure("UPSTREAM_UNAVAILABLE", "The hub could not be reached.")
  case UpstreamStatus extends ScrapeFailure("UPSTREAM_STATUS", "The hub returned an HTTP status other than 200.")
  case ExpositionInvalid extends ScrapeFailure("EXPOSITION_INVALID", "The metrics exposition was rejected.")
  case SensorConflict
      extends ScrapeFailure("SENSOR_CONFLICT", "A sensor id on this hub is already stored with a different MAC.")

  def isValidStatus(status: Option[Int]): Boolean =
    this match
      case UpstreamUnavailable => status.isEmpty
      case UpstreamStatus      => status.exists(ScrapeFailure.isUpstreamErrorStatus)
      case ExpositionInvalid | SensorConflict => status.contains(ScrapeOutcome.UpstreamOk)

object ScrapeFailure:
  private val ByCode: Map[String, ScrapeFailure] =
    values.iterator.map(failure => failure.code -> failure).toMap

  def isUpstreamErrorStatus(code: Int): Boolean =
    code >= 100 && code <= 599 && code != ScrapeOutcome.UpstreamOk

  def fromCode(code: String): Option[ScrapeFailure] = ByCode.get(code)
