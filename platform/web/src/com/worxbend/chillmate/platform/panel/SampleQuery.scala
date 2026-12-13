package com.worxbend.chillmate.platform.panel

private[panel] final case class SampleQuery(hub: String, sensor: RoomId, gauge: Gauge, interval: Interval)
