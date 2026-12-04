package com.worxbend.chillmate.platform.dash

final case class SensorCard(displayName: String, mac: String, gauges: Vector[GaugeReading])
