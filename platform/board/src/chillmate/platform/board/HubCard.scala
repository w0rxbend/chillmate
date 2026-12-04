package chillmate.platform.board

final case class HubCard(name: String, metricsUrl: String, sensors: Vector[SensorCard])
