package com.worxbend.chillmate.platform.domain

/** Flat form of a scrape outcome, as the scrape table and the JSON body hold it. */
final case class ScrapeRow(
    state: String,
    httpStatus: Option[Int],
    sensorCount: Int,
    sampleCount: Int,
    errorCode: Option[String],
    errorDetail: Option[String],
):
  /** None for a row this service never writes, such as an unknown state, invalid counts, or mismatched status. */
  def outcome: Option[ScrapeOutcome] =
    state match
      case ScrapeRow.SucceededState if isValidSuccess =>
        Some(ScrapeOutcome.Succeeded(sensorCount, sampleCount))
      case ScrapeRow.FailedState =>
        errorCode
          .flatMap(ScrapeFailure.fromCode)
          .filter(validFailureStatus)
          .map(failure => ScrapeOutcome.Failed(failure, httpStatus))
      case _ => None

  private def isValidSuccess: Boolean =
    httpStatus.contains(ScrapeOutcome.UpstreamOk) &&
      sensorCount >= 0 &&
      sampleCount >= 0 &&
      errorCode.isEmpty &&
      errorDetail.isEmpty

  private def validFailureStatus(failure: ScrapeFailure): Boolean =
    failure match
      case ScrapeFailure.UpstreamUnavailable => httpStatus.isEmpty
      case ScrapeFailure.UpstreamStatus      => httpStatus.exists(_ != ScrapeOutcome.UpstreamOk)
      case ScrapeFailure.ExpositionInvalid | ScrapeFailure.SensorConflict =>
        httpStatus.contains(ScrapeOutcome.UpstreamOk)

object ScrapeRow:
  val SucceededState: String = "SUCCEEDED"
  val FailedState: String = "FAILED"

  def of(outcome: ScrapeOutcome): ScrapeRow =
    outcome match
      case ScrapeOutcome.Succeeded(sensors, samples) =>
        ScrapeRow(SucceededState, Some(ScrapeOutcome.UpstreamOk), sensors, samples, None, None)
      case ScrapeOutcome.Failed(failure, status) =>
        ScrapeRow(FailedState, status, 0, 0, Some(failure.code), Some(failure.detail))
