package com.worxbend.chillmate.platform.dash

/** A hub resource name such as hubs/hall. Only a name that passes the pattern exists, so it is safe in a URL path. */
opaque type HubName = String

object HubName:
  private val Pattern = "^hubs/[a-z][a-z0-9-]{2,61}[a-z0-9]$".r

  given Ordering[HubName] = Ordering.String

  def from(raw: String): Option[HubName] = Option(raw).filter(Pattern.matches)

  extension (name: HubName) def value: String = name
