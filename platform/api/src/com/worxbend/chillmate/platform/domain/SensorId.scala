package com.worxbend.chillmate.platform.domain

/** A sensor id: a hub-shaped display name, or "s" plus a generated token. */
opaque type SensorId = String

object SensorId:
  def from(raw: String): Option[SensorId] = Option.when(IdPattern.isSensor(raw))(raw)

  def fromToken(token: String): SensorId = "s" + token

  /** For an id this service wrote before, such as a stored row or a page cursor key. */
  def trusted(raw: String): SensorId = raw

  given Ordering[SensorId] = Ordering.String

  extension (id: SensorId) def value: String = id
