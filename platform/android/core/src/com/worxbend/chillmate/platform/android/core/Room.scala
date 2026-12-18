package com.worxbend.chillmate.platform.android.core

/** A sensor resource name, such as hubs/home/sensors/living-room. */
opaque type RoomId = String

object RoomId:
  given Ordering[RoomId] = Ordering.String

  def apply(name: String): RoomId =
    require(name != null && name.nonEmpty, "RoomId must be non-empty.")
    name

  def from(raw: String): Option[RoomId] = Option(raw).filter(_.nonEmpty)

  private val Sensors: String = "/sensors/"

  extension (id: RoomId)
    def value: String = id

    /** The hub's resource name, such as hubs/home: the part before /sensors/. Empty for a name without it.
      * A sensor's history needs only its own name, so it loads even when the sensor is not in the list.
      */
    def hub: String =
      val at = id.lastIndexOf(Sensors)
      if at < 0 then "" else id.substring(0, at)

/** One reading of one gauge, and the scrape time it was stored at. */
final case class Reading(gauge: Gauge, value: Double, observedAtMillis: Long)

/** One sensor: its hub, its name, and its latest readings. hub is the hub resource name. */
final case class Room(id: RoomId, hub: String, title: String, mac: String, readings: Vector[Reading]):
  def value(gauge: Gauge): Option[Double] =
    readings.find(reading => reading.gauge == gauge && reading.value.isFinite).map(_.value)

  /** Seconds since the hub last heard the sensor: its age at the scrape plus the time since. */
  def silentSeconds(nowMillis: Long): Option[Double] =
    readings.find(_.gauge == Gauge.Age).map { age =>
      age.value + math.max(0L, nowMillis - age.observedAtMillis).toDouble / Room.MillisPerSecond
    }

  def freshness(nowMillis: Long): Freshness = Freshness.of(silentSeconds(nowMillis))

object Room:
  private val MillisPerSecond: Double = 1000d

  /** Unknown metrics, non-finite values, and samples with an unreadable time are left out. */
  def fromWire(hub: String, row: SensorRow): Room =
    val readings = row.latest.flatMap { sample =>
      for
        gauge <- Gauge.of(sample.metric)
        at <- Instants.millis(sample.observedAt)
        if sample.value.isFinite
      yield Reading(gauge, sample.value, at)
    }
    Room(RoomId(row.name), hub, row.displayName, row.mac, readings)
