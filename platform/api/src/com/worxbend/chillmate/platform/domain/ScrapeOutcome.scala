package com.worxbend.chillmate.platform.domain

sealed trait ScrapeOutcome

object ScrapeOutcome:
  val UpstreamOk: Int = 200

  /** The hub answered 200 and every sample was stored. */
  final case class Succeeded(sensorCount: Int, sampleCount: Int) extends ScrapeOutcome:
    require(
      sensorCount >= 0 && sampleCount >= 0,
      s"ScrapeOutcome.Succeeded counts must be non-negative (sensorCount=$sensorCount, sampleCount=$sampleCount).",
    )

  final case class Failed(failure: ScrapeFailure, upstreamStatus: Option[Int]) extends ScrapeOutcome:
    require(
      failure.isValidStatus(upstreamStatus),
      s"Invalid upstreamStatus $upstreamStatus for ScrapeFailure.$failure.",
    )

  def upstreamUnavailable: Failed = Failed(ScrapeFailure.UpstreamUnavailable, None)

  def upstreamStatus(status: Int): Failed = Failed(ScrapeFailure.UpstreamStatus, Some(status))

  def expositionInvalid: Failed = Failed(ScrapeFailure.ExpositionInvalid, Some(UpstreamOk))

  def sensorConflict: Failed = Failed(ScrapeFailure.SensorConflict, Some(UpstreamOk))
