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
      case ScrapeRow.FailedState if sensorCount == 0 && sampleCount == 0 =>
        errorCode
          .flatMap(ScrapeFailure.fromCode)
          .filter(_.isValidStatus(httpStatus))
          .map(failure => ScrapeOutcome.Failed(failure, httpStatus))
      case _ => None

  private def isValidSuccess: Boolean =
    httpStatus.contains(ScrapeOutcome.UpstreamOk) && hasNonNegativeCounts && hasNoErrorFields

  private def hasNonNegativeCounts: Boolean =
    sensorCount >= 0 && sampleCount >= 0

  private def hasNoErrorFields: Boolean =
    errorCode.isEmpty && errorDetail.isEmpty

object ScrapeRow:
  val SucceededState: String = "SUCCEEDED"
  val FailedState: String = "FAILED"

  def of(outcome: ScrapeOutcome): ScrapeRow =
    outcome match
      case ScrapeOutcome.Succeeded(sensors, samples) =>
        ScrapeRow(SucceededState, Some(ScrapeOutcome.UpstreamOk), sensors, samples, None, None)
      case ScrapeOutcome.Failed(failure, status) =>
        ScrapeRow(FailedState, status, 0, 0, Some(failure.code), Some(failure.detail))
