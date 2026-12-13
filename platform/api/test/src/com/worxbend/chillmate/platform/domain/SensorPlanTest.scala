package com.worxbend.chillmate.platform.domain

import java.time.Instant
import wvlet.uni.test.UniTest

class SensorPlanTest extends UniTest:
  private val Hall = HubId.trusted("hall")
  private val Now = Instant.parse("2026-12-13T10:00:00Z")
  private val Mac1 = "A4:C1:38:00:00:01"
  private val Mac2 = "A4:C1:38:00:00:02"
  private val Mac3 = "A4:C1:38:00:00:03"

  test("intra-scrape hub-shaped name with distinct MACs conflicts without advancing IdSource") {
    val ids = new SequenceIds
    val gauges = Vector(
      GaugeSample("mijia_temperature_celsius", "A Room", Mac3, 20.0),
      GaugeSample("mijia_temperature_celsius", "living-room", Mac1, 21.0),
      GaugeSample("mijia_temperature_celsius", "living-room", Mac2, 22.0),
    )

    assert(SensorPlan.assign(Hall, Vector.empty, gauges, ids) == SensorPlan.Conflict)
    assert(ids.sensorToken() == "00000000000000000001")
  }

  test("pre-existing hub-shaped conflict does not advance IdSource for earlier token groups") {
    val ids = new SequenceIds
    val existing = Vector(SensorRecord(Hall, SensorId.trusted("living-room"), "living-room", Mac1))
    val gauges = Vector(
      GaugeSample("mijia_temperature_celsius", "A Room", Mac3, 20.0),
      GaugeSample("mijia_temperature_celsius", "living-room", Mac2, 22.0),
    )

    assert(SensorPlan.assign(Hall, existing, gauges, ids) == SensorPlan.Conflict)
    assert(ids.sensorToken() == "00000000000000000001")
  }

  test("assign resolves stored and created sensors in deterministic order") {
    val ids = new SequenceIds
    val storedNamed = SensorRecord(Hall, SensorId.trusted("kitchen"), "kitchen", Mac1)
    val storedToken = SensorRecord(Hall, SensorId.fromToken("aaaaaaaaaaaaaaaaaaaa"), "A Room", Mac1)
    val gauges = Vector(
      GaugeSample("mijia_temperature_celsius", "living-room", Mac2, 21.5),
      GaugeSample("mijia_temperature_celsius", "A Room", Mac2, 19.0),
      GaugeSample("mijia_temperature_celsius", "kitchen", Mac1, 23.0),
      GaugeSample("mijia_temperature_celsius", "A Room", Mac1, 18.5),
    )

    SensorPlan.assign(Hall, Vector(storedNamed, storedToken), gauges, ids) match
      case SensorPlan.Conflict => fail("Expected SensorPlan.Ready.")
      case SensorPlan.Ready(groups) =>
        assert(groups.map(group => (group.sensor.displayName, group.sensor.mac, group.origin)) == Vector(
          ("A Room", Mac1, SensorOrigin.Stored),
          ("A Room", Mac2, SensorOrigin.Created),
          ("kitchen", Mac1, SensorOrigin.Stored),
          ("living-room", Mac2, SensorOrigin.Created),
        ))
        assert(groups(0).sensor.sensorId == storedToken.sensorId)
        assert(groups(1).sensor.sensorId == SensorId.fromToken("00000000000000000001"))
        assert(groups(3).sensor.sensorId == SensorId.trusted("living-room"))
  }

  test("ScrapePlan turns intra-scrape conflict into SensorConflict without consuming ids") {
    val ids = new SequenceIds
    val commit = ScrapeCommit(
      Hall,
      ResourceId.trusted("00000000000000000099"),
      ScrapeTimes(Now, Now, Now),
      "http://127.0.0.1/metrics",
      Right(
        Vector(
          GaugeSample("mijia_temperature_celsius", "A Room", Mac3, 20.0),
          GaugeSample("mijia_temperature_celsius", "living-room", Mac1, 21.0),
          GaugeSample("mijia_temperature_celsius", "living-room", Mac2, 22.0),
        )
      ),
    )

    val plan = ScrapePlan.of(commit, Vector.empty, ids)
    assert(plan.newSensors.isEmpty)
    assert(plan.samples.isEmpty)
    assert(plan.record.outcome == ScrapeOutcome.Failed(ScrapeFailure.SensorConflict, Some(ScrapeOutcome.UpstreamOk)))
    assert(ids.sensorToken() == "00000000000000000001")
  }

  test("ScrapePlan.of emits only newly created sensors and all samples") {
    val ids = new SequenceIds
    val existing = Vector(SensorRecord(Hall, SensorId.trusted("kitchen"), "kitchen", Mac1))
    val commit = ScrapeCommit(
      Hall,
      ResourceId.trusted("00000000000000000099"),
      ScrapeTimes(Now, Now, Now),
      "http://127.0.0.1/metrics",
      Right(
        Vector(
          GaugeSample("mijia_temperature_celsius", "kitchen", Mac1, 22.0),
          GaugeSample("mijia_humidity_percent", "living-room", Mac2, 48.0),
        )
      ),
    )

    val plan = ScrapePlan.of(commit, existing, ids)
    assert(plan.newSensors == Vector(SensorRecord(Hall, SensorId.trusted("living-room"), "living-room", Mac2)))
    assert(plan.samples.size == 2)
    assert(plan.record.outcome == ScrapeOutcome.Succeeded(2, 2))
  }

  test("non-hub display names reuse stored tokens per (name, mac) and allocate distinct tokens for different MACs") {
    val ids = new SequenceIds
    val storedToken = SensorRecord(Hall, SensorId.fromToken("bbbbbbbbbbbbbbbbbbbb"), "Living Room", Mac1)
    val gauges = Vector(
      GaugeSample("mijia_temperature_celsius", "Living Room", Mac1, 21.0),
      GaugeSample("mijia_humidity_percent", "Living Room", Mac1, 45.0),
      GaugeSample("mijia_temperature_celsius", "Living Room", Mac2, 22.0),
    )

    SensorPlan.assign(Hall, Vector(storedToken), gauges, ids) match
      case SensorPlan.Conflict => fail("Expected SensorPlan.Ready for non-hub display names with distinct MACs.")
      case SensorPlan.Ready(groups) =>
        assert(groups.size == 2)
        assert(groups(0).sensor == storedToken)
        assert(groups(0).origin == SensorOrigin.Stored)
        assert(groups(0).gauges.size == 2)
        assert(groups(1).sensor.sensorId == SensorId.fromToken("00000000000000000001"))
        assert(groups(1).sensor.displayName == "Living Room")
        assert(groups(1).sensor.mac == Mac2)
        assert(groups(1).origin == SensorOrigin.Created)
        // Only one token was consumed for Mac2; Mac1 reused storedToken.
        assert(ids.sensorToken() == "00000000000000000002")
  }

  test("empty gauges and reusing an existing hub-shaped sensor create no new sensors or tokens") {
    val assignIds = new SequenceIds
    val existing = Vector(SensorRecord(Hall, SensorId.trusted("living-room"), "living-room", Mac1))

    assert(SensorPlan.assign(Hall, existing, Vector.empty, assignIds) == SensorPlan.Ready(Vector.empty))
    val reuseGauges = Vector(
      GaugeSample("mijia_temperature_celsius", "living-room", Mac1, 23.0),
      GaugeSample("mijia_humidity_percent", "living-room", Mac1, 50.0),
    )
    SensorPlan.assign(Hall, existing, reuseGauges, assignIds) match
      case SensorPlan.Conflict => fail("Expected SensorPlan.Ready when reusing an existing hub-shaped sensor.")
      case SensorPlan.Ready(groups) =>
        assert(groups.size == 1)
        assert(groups.head.origin == SensorOrigin.Stored)
        assert(groups.head.gauges.size == 2)
    assert(assignIds.sensorToken() == "00000000000000000001")

    val planIds = new SequenceIds
    val emptyCommit = ScrapeCommit(
      Hall,
      ResourceId.trusted("00000000000000000098"),
      ScrapeTimes(Now, Now, Now),
      "http://127.0.0.1/metrics",
      Right(Vector.empty),
    )
    val emptyPlan = ScrapePlan.of(emptyCommit, existing, planIds)
    assert(emptyPlan.newSensors.isEmpty)
    assert(emptyPlan.samples.isEmpty)
    assert(emptyPlan.record.outcome == ScrapeOutcome.Succeeded(0, 0))
    assert(planIds.sensorToken() == "00000000000000000001")

    val reuseCommit = emptyCommit.copy(capture = Right(reuseGauges))
    val reusePlan = ScrapePlan.of(reuseCommit, existing, planIds)
    assert(reusePlan.newSensors.isEmpty)
    assert(reusePlan.samples.size == 2)
    assert(reusePlan.record.outcome == ScrapeOutcome.Succeeded(1, 2))
  }
