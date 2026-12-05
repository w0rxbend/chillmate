package com.worxbend.chillmate.platform.panel

import scala.scalajs.js

/** A sensor resource name, such as hubs/home/sensors/living-room. */
private[panel] opaque type RoomId = String

private[panel] object RoomId:
  def apply(name: String): RoomId = name

  extension (id: RoomId) def value: String = id

/** One reading of one gauge, and the scrape time it was stored at. */
private[panel] final case class Reading(gauge: Gauge, value: Double, observedAtMillis: Double)

/** One sensor on the dashboard: where it lives, its name, and its latest readings. */
private[panel] final case class Room(id: RoomId, hub: String, title: String, mac: String, readings: Vector[Reading]):
  def value(gauge: Gauge): Option[Double] = readings.find(_.gauge == gauge).map(_.value)

  /** Seconds since the hub last heard the sensor: its age at the scrape plus the time since. */
  def silentSeconds(nowMillis: Double): Option[Double] =
    val MillisPerSecond = 1000d
    for
      age <- value(Gauge.Age)
      scrapedAt <- readings.map(_.observedAtMillis).maxOption
    yield age + math.max(0d, nowMillis - scrapedAt) / MillisPerSecond

  def freshness(nowMillis: Double): Freshness = Freshness.of(silentSeconds(nowMillis))

private[panel] object Room:
  /** Unknown metrics and samples with an unreadable time are left out. */
  def fromWire(hub: String, row: SensorRow): Room =
    val readings = row.latest_samples.toVector.flatMap { sample =>
      val at = js.Date.parse(sample.observed_at)
      Gauge.of(sample.metric).filter(_ => !at.isNaN).map(Reading(_, sample.value, at))
    }
    Room(RoomId(row.name), hub, row.display_name, row.mac, readings)
