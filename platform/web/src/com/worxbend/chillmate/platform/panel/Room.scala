package com.worxbend.chillmate.platform.panel

import scala.scalajs.js

/** A sensor resource name, such as hubs/home/sensors/living-room. */
private[panel] opaque type RoomId = String

private[panel] object RoomId:
  given Ordering[RoomId] = Ordering.String

  def apply(name: String): RoomId =
    require(name != null && name.nonEmpty, "RoomId must be non-empty.")
    name

  def from(raw: String): Option[RoomId] =
    Option(raw).filter(_.nonEmpty)

  extension (id: RoomId) def value: String = id

/** One reading of one gauge, and the scrape time it was stored at. */
private[panel] final case class Reading(gauge: Gauge, value: Double, observedAtMillis: Double)

/** One sensor on the dashboard: where it lives, its name, and its latest readings. */
private[panel] final case class Room(id: RoomId, hub: String, title: String, mac: String, readings: Vector[Reading]):
  def value(gauge: Gauge): Option[Double] =
    readings.find(reading => reading.gauge == gauge && reading.value.isFinite).map(_.value)

  /** Seconds since the hub last heard the sensor: its age at the scrape plus the time since. */
  def silentSeconds(nowMillis: Double): Option[Double] =
    readings.find(_.gauge == Gauge.Age).map { age =>
      age.value + math.max(0d, nowMillis - age.observedAtMillis) / Room.MillisPerSecond
    }

  def freshness(nowMillis: Double): Freshness = Freshness.of(silentSeconds(nowMillis))

private[panel] object Room:
  private val MillisPerSecond: Double = 1000d

  /** Unknown metrics, non-finite values, and samples with an unreadable time are left out. */
  def fromWire(hub: String, row: SensorRow): Room =
    val readings = Vector.newBuilder[Reading]
    row.latest_samples.foreach { sample =>
      val at = js.Date.parse(sample.observed_at)
      if !at.isNaN && sample.value.isFinite then
        Gauge.of(sample.metric).foreach(gauge => readings += Reading(gauge, sample.value, at))
    }
    Room(RoomId(row.name), hub, row.display_name, row.mac, readings.result())
