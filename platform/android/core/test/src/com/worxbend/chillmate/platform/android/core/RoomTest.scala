package com.worxbend.chillmate.platform.android.core

import wvlet.uni.test.UniTest

class RoomTest extends UniTest:
  private val at: Long = Instants.millis("2026-12-02T15:04:05Z").get

  test("fromWire keeps known gauges and drops unknown metrics and unreadable times") {
    val row = SensorRow(
      "hubs/hall/sensors/loft",
      "loft",
      "AA",
      Vector(
        SampleRow("mijia_temperature_celsius", 21.5, "2026-12-02T15:04:05Z"),
        SampleRow("mijia_unknown_thing", 1, "2026-12-02T15:04:05Z"),
        SampleRow("mijia_humidity_percent", 40, "yesterday"),
        SampleRow("mijia_battery_percent", 90, "2026-12-02T17:04:05+02:00"),
      ),
    )
    val room = Room.fromWire("hubs/hall", row)
    assert(room.id.value == "hubs/hall/sensors/loft")
    assert(room.hub == "hubs/hall")
    assert(room.readings.map(_.gauge) == Vector(Gauge.Temperature, Gauge.Battery))
    assert(room.readings(1).observedAtMillis == at)
    assert(room.value(Gauge.Temperature) == Some(21.5))
    assert(room.value(Gauge.Humidity) == None)
  }

  test("silentSeconds is the stored age plus the time since the scrape, never negative") {
    val room = RoomTest.room(age = Some(12d), observedAt = at)
    assert(room.silentSeconds(at) == Some(12d))
    assert(room.silentSeconds(at + 60000L) == Some(72d))
    assert(room.silentSeconds(at - 60000L) == Some(12d))
    assert(RoomTest.room(age = None, observedAt = at).silentSeconds(at) == None)
  }

  test("freshness turns amber after 5 minutes and red after 30") {
    val room = RoomTest.room(age = Some(0d), observedAt = at)
    assert(room.freshness(at + 300000L) == Freshness.Live)
    assert(room.freshness(at + 300001L) == Freshness.Late)
    assert(room.freshness(at + 1800000L) == Freshness.Late)
    assert(room.freshness(at + 1800001L) == Freshness.Silent)
    assert(RoomTest.room(age = None, observedAt = at).freshness(at) == Freshness.Unknown)
  }

  test("freshness words match the web panel") {
    assert(Freshness.text(Some(10d)) == "Live")
    assert(Freshness.text(Some(420d)) == "7 min ago")
    assert(Freshness.text(Some(7200d)) == "No signal, 2 h ago")
    assert(Freshness.text(Some(13d * 86400d)) == "No signal, 13 d ago")
    assert(Freshness.text(None) == "No readings yet")
    assert(Freshness.of(Some(Double.NaN)) == Freshness.Unknown)
  }

  test("RoomId refuses empty names") {
    assert(RoomId.from("") == None)
    assert(RoomId.from(null) == None)
    assert(RoomId.from("hubs/a/sensors/b").map(_.value) == Some("hubs/a/sensors/b"))
    intercept[IllegalArgumentException](RoomId(""))
  }

object RoomTest:
  def room(age: Option[Double], observedAt: Long, values: Map[Gauge, Double] = Map.empty): Room =
    val readings = values.toVector.map((gauge, value) => Reading(gauge, value, observedAt)) ++
      age.toVector.map(Reading(Gauge.Age, _, observedAt))
    Room(RoomId("hubs/hall/sensors/loft"), "hubs/hall", "loft", "AA:BB", readings)
