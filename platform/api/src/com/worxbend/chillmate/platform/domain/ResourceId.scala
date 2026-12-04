package com.worxbend.chillmate.platform.domain

/** A generated sample or scrape id. */
opaque type ResourceId = String

object ResourceId:
  def from(raw: String): Option[ResourceId] = Option.when(IdPattern.isResource(raw))(raw)

  /** For an id from IdSource, or one this service wrote before. */
  def trusted(raw: String): ResourceId = raw

  given Ordering[ResourceId] = Ordering.String

  extension (id: ResourceId) def value: String = id
