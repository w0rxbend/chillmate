package com.worxbend.chillmate.platform.domain

/** A hub id that matched the hub id pattern. */
opaque type HubId = String

object HubId:
  def from(raw: String): Option[HubId] = Option.when(IdPattern.isHub(raw))(raw)

  /** For an id this service wrote before, such as a stored row or a page cursor key. */
  def trusted(raw: String): HubId =
    require(IdPattern.isHub(raw), s"Invalid HubId: $raw")
    raw

  given Ordering[HubId] = Ordering.String

  extension (id: HubId) def value: String = id
