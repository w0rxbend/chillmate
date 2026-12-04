package com.worxbend.chillmate.platform.domain

final case class SensorRecord(hubId: HubId, sensorId: SensorId, displayName: String, mac: String)
