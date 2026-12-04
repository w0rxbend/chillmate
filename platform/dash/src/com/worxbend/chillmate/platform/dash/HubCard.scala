package com.worxbend.chillmate.platform.dash

final case class HubCard(name: HubName, metricsUrl: String, sensors: Vector[SensorCard])
