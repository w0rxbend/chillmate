package com.worxbend.chillmate.platform.domain

import wvlet.uni.test.UniTest

class ScrapeRowTest extends UniTest:
  test("ScrapeRow.of round-trips every valid ScrapeOutcome") {
    val outcomes = Vector(
      ScrapeOutcome.Succeeded(0, 0),
      ScrapeOutcome.Succeeded(2, 12),
      ScrapeOutcome.Failed(ScrapeFailure.UpstreamUnavailable, None),
      ScrapeOutcome.Failed(ScrapeFailure.UpstreamStatus, Some(503)),
      ScrapeOutcome.Failed(ScrapeFailure.UpstreamStatus, Some(302)),
      ScrapeOutcome.Failed(ScrapeFailure.ExpositionInvalid, Some(ScrapeOutcome.UpstreamOk)),
      ScrapeOutcome.Failed(ScrapeFailure.SensorConflict, Some(ScrapeOutcome.UpstreamOk)),
    )

    outcomes.foreach { expected =>
      assert(ScrapeRow.of(expected).outcome == Some(expected))
    }
  }

  test("ScrapeRow.outcome rejects invalid Succeeded rows") {
    val valid = ScrapeRow(ScrapeRow.SucceededState, Some(ScrapeOutcome.UpstreamOk), 1, 2, None, None)
    assert(valid.outcome == Some(ScrapeOutcome.Succeeded(1, 2)))

    val invalid = Vector(
      valid.copy(httpStatus = None),
      valid.copy(httpStatus = Some(500)),
      valid.copy(sensorCount = -1),
      valid.copy(sampleCount = -1),
      valid.copy(errorCode = Some(ScrapeFailure.SensorConflict.code)),
      valid.copy(errorDetail = Some("unexpected detail")),
    )
    invalid.foreach { row =>
      assert(row.outcome.isEmpty)
    }
  }

  test("ScrapeRow.outcome enforces status invariants per ScrapeFailure kind") {
    val invalid = Vector(
      ScrapeRow(ScrapeRow.FailedState, Some(200), 0, 0, Some(ScrapeFailure.UpstreamUnavailable.code), None),
      ScrapeRow(ScrapeRow.FailedState, Some(503), 0, 0, Some(ScrapeFailure.UpstreamUnavailable.code), None),
      ScrapeRow(ScrapeRow.FailedState, None, 0, 0, Some(ScrapeFailure.UpstreamStatus.code), None),
      ScrapeRow(ScrapeRow.FailedState, Some(200), 0, 0, Some(ScrapeFailure.UpstreamStatus.code), None),
      ScrapeRow(ScrapeRow.FailedState, None, 0, 0, Some(ScrapeFailure.ExpositionInvalid.code), None),
      ScrapeRow(ScrapeRow.FailedState, Some(500), 0, 0, Some(ScrapeFailure.ExpositionInvalid.code), None),
      ScrapeRow(ScrapeRow.FailedState, None, 0, 0, Some(ScrapeFailure.SensorConflict.code), None),
      ScrapeRow(ScrapeRow.FailedState, Some(409), 0, 0, Some(ScrapeFailure.SensorConflict.code), None),
      ScrapeRow(ScrapeRow.FailedState, None, 0, 0, None, None),
      ScrapeRow(ScrapeRow.FailedState, Some(500), 0, 0, Some("UNKNOWN_CODE"), None),
      ScrapeRow("PENDING", Some(200), 0, 0, None, None),
    )

    invalid.foreach { row =>
      assert(row.outcome.isEmpty)
    }
  }
