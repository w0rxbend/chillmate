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

  test("ScrapeRow.outcome rejects non-zero counts on FailedState and out-of-range UpstreamStatus codes") {
    val invalid = Vector(
      ScrapeRow(ScrapeRow.FailedState, None, 1, 0, Some(ScrapeFailure.UpstreamUnavailable.code), None),
      ScrapeRow(ScrapeRow.FailedState, None, 0, 1, Some(ScrapeFailure.UpstreamUnavailable.code), None),
      ScrapeRow(ScrapeRow.FailedState, Some(503), 1, 0, Some(ScrapeFailure.UpstreamStatus.code), None),
      ScrapeRow(ScrapeRow.FailedState, Some(503), 0, 1, Some(ScrapeFailure.UpstreamStatus.code), None),
      ScrapeRow(ScrapeRow.FailedState, Some(503), -1, 0, Some(ScrapeFailure.UpstreamStatus.code), None),
      ScrapeRow(ScrapeRow.FailedState, Some(503), 0, -1, Some(ScrapeFailure.UpstreamStatus.code), None),
      ScrapeRow(ScrapeRow.FailedState, Some(200), 1, 0, Some(ScrapeFailure.ExpositionInvalid.code), None),
      ScrapeRow(ScrapeRow.FailedState, Some(200), 0, 1, Some(ScrapeFailure.ExpositionInvalid.code), None),
      ScrapeRow(ScrapeRow.FailedState, Some(200), 1, 0, Some(ScrapeFailure.SensorConflict.code), None),
      ScrapeRow(ScrapeRow.FailedState, Some(200), 0, 1, Some(ScrapeFailure.SensorConflict.code), None),
      ScrapeRow(ScrapeRow.FailedState, Some(-1), 0, 0, Some(ScrapeFailure.UpstreamStatus.code), None),
      ScrapeRow(ScrapeRow.FailedState, Some(99), 0, 0, Some(ScrapeFailure.UpstreamStatus.code), None),
      ScrapeRow(ScrapeRow.FailedState, Some(600), 0, 0, Some(ScrapeFailure.UpstreamStatus.code), None),
      ScrapeRow(ScrapeRow.FailedState, Some(0), 0, 0, Some(ScrapeFailure.UpstreamStatus.code), None),
    )

    invalid.foreach { row =>
      assert(row.outcome.isEmpty)
    }

    assert(
      ScrapeRow.of(ScrapeOutcome.upstreamUnavailable).errorDetail == Some("The hub could not be reached.")
    )
    assert(
      ScrapeRow.of(ScrapeOutcome.upstreamStatus(503)).errorDetail ==
        Some("The hub returned an HTTP status other than 200.")
    )
    assert(
      ScrapeRow.of(ScrapeOutcome.expositionInvalid).errorDetail == Some("The metrics exposition was rejected.")
    )
    assert(
      ScrapeRow.of(ScrapeOutcome.sensorConflict).errorDetail ==
        Some("A sensor id on this hub is already stored with a different MAC.")
    )
  }

  test("ScrapeFailure.isValidStatus, ScrapeOutcome guards, and smart constructors enforce invariants") {
    assert(ScrapeFailure.isUpstreamErrorStatus(100))
    assert(ScrapeFailure.isUpstreamErrorStatus(199))
    assert(ScrapeFailure.isUpstreamErrorStatus(201))
    assert(ScrapeFailure.isUpstreamErrorStatus(599))
    assert(!ScrapeFailure.isUpstreamErrorStatus(-1))
    assert(!ScrapeFailure.isUpstreamErrorStatus(0))
    assert(!ScrapeFailure.isUpstreamErrorStatus(99))
    assert(!ScrapeFailure.isUpstreamErrorStatus(200))
    assert(!ScrapeFailure.isUpstreamErrorStatus(600))

    assert(ScrapeFailure.UpstreamStatus.isValidStatus(Some(100)))
    assert(ScrapeFailure.UpstreamStatus.isValidStatus(Some(199)))
    assert(ScrapeFailure.UpstreamStatus.isValidStatus(Some(201)))
    assert(ScrapeFailure.UpstreamStatus.isValidStatus(Some(599)))
    assert(!ScrapeFailure.UpstreamStatus.isValidStatus(None))
    assert(!ScrapeFailure.UpstreamStatus.isValidStatus(Some(99)))
    assert(!ScrapeFailure.UpstreamStatus.isValidStatus(Some(200)))
    assert(!ScrapeFailure.UpstreamStatus.isValidStatus(Some(600)))

    assert(ScrapeOutcome.upstreamUnavailable == ScrapeOutcome.Failed(ScrapeFailure.UpstreamUnavailable, None))
    assert(ScrapeOutcome.upstreamStatus(503) == ScrapeOutcome.Failed(ScrapeFailure.UpstreamStatus, Some(503)))
    assert(ScrapeOutcome.expositionInvalid == ScrapeOutcome.Failed(ScrapeFailure.ExpositionInvalid, Some(200)))
    assert(ScrapeOutcome.sensorConflict == ScrapeOutcome.Failed(ScrapeFailure.SensorConflict, Some(200)))

    val _ = intercept[IllegalArgumentException](ScrapeOutcome.Succeeded(-1, 0))
    val _ = intercept[IllegalArgumentException](ScrapeOutcome.Succeeded(0, -1))
    val _ = intercept[IllegalArgumentException](ScrapeOutcome.Failed(ScrapeFailure.UpstreamUnavailable, Some(503)))
    val _ = intercept[IllegalArgumentException](ScrapeOutcome.Failed(ScrapeFailure.UpstreamStatus, None))
    val _ = intercept[IllegalArgumentException](ScrapeOutcome.upstreamStatus(200))
    val _ = intercept[IllegalArgumentException](ScrapeOutcome.upstreamStatus(99))
    val _ = intercept[IllegalArgumentException](ScrapeOutcome.upstreamStatus(600))
    val _ = intercept[IllegalArgumentException](ScrapeOutcome.Failed(ScrapeFailure.ExpositionInvalid, None))
    val _ = intercept[IllegalArgumentException](ScrapeOutcome.Failed(ScrapeFailure.ExpositionInvalid, Some(500)))
    val _ = intercept[IllegalArgumentException](ScrapeOutcome.Failed(ScrapeFailure.SensorConflict, Some(409)))
  }

  test("ScrapeFailure.fromCode resolves every enum code and returns None for unknown or null codes") {
    ScrapeFailure.values.foreach { failure =>
      assert(ScrapeFailure.fromCode(failure.code) == Some(failure))
    }
    assert(ScrapeFailure.fromCode("UNKNOWN_CODE").isEmpty)
    assert(ScrapeFailure.fromCode("").isEmpty)
    assert(ScrapeFailure.fromCode(null).isEmpty)
  }
