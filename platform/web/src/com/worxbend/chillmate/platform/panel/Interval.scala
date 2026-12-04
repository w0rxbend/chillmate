package com.worxbend.chillmate.platform.panel

/** RFC 3339 instants for interval_start and interval_end. */
private[panel] final case class Interval(start: String, end: String)
