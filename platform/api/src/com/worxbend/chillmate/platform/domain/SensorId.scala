package com.worxbend.chillmate.platform.domain

/** A sensor id: a hub-shaped display name, or "s" plus a generated token. */
opaque type SensorId = String

object SensorId:
  def from(raw: String): Option[SensorId] = Option.when(IdPattern.isSensor(raw))(raw)

  def fromHub(hubId: HubId): SensorId = hubId.value

  def fromToken(token: String): SensorId =
    require(token != null, "SensorId token must not be null.")
    val candidate = "s" + token
    require(IdPattern.isSensorToken(candidate), s"Invalid SensorId token: $token")
    candidate

  /** For an id this service wrote before, such as a stored row or a page cursor key. */
  def trusted(raw: String): SensorId =
    require(IdPattern.isSensor(raw), s"Invalid SensorId: $raw")
    raw

  given Ordering[SensorId] = Ordering.String

  extension (id: SensorId) def value: String = id
