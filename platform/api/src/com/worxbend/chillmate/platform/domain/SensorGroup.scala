package com.worxbend.chillmate.platform.domain

final case class SensorGroup(sensor: SensorRecord, origin: SensorOrigin, gauges: Vector[GaugeSample])
