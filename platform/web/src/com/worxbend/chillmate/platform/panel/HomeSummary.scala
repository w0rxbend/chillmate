package com.worxbend.chillmate.platform.panel

/** A room and one of its values, such as the warmest room and its temperature. */
private[panel] final case class RoomValue(room: Room, value: Double)

/** The figures across every room that the header shows. Silent rooms are left out of them. */
private[panel] final case class HomeSummary(
    meanTemperature: Option[Double],
    meanHumidity: Option[Double],
    warmest: Option[RoomValue],
    coolest: Option[RoomValue],
    live: Int,
    total: Int,
)

private[panel] object HomeSummary:
  def of(rooms: Vector[Room], nowMillis: Double): HomeSummary =
    val heard = rooms.filter(room => room.freshness(nowMillis) != Freshness.Silent)
    val temperatures = valuesOf(heard, Gauge.Temperature)
    HomeSummary(
      mean(temperatures.map(_.value)),
      mean(valuesOf(heard, Gauge.Humidity).map(_.value)),
      temperatures.maxByOption(_.value),
      temperatures.minByOption(_.value),
      rooms.count(_.freshness(nowMillis).isLive),
      rooms.length,
    )

  private def valuesOf(rooms: Vector[Room], gauge: Gauge): Vector[RoomValue] =
    rooms.flatMap(room => room.value(gauge).map(RoomValue(room, _)))

  private def mean(values: Vector[Double]): Option[Double] =
    Option.when(values.nonEmpty)(values.sum / values.length)
