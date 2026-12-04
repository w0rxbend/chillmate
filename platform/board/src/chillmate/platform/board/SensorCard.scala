package chillmate.platform.board

final case class SensorCard(displayName: String, mac: String, gauges: Vector[GaugeReading])
