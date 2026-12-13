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
    val acc = SummaryAcc()
    rooms.foreach(acc.add(_, nowMillis))
    acc.build(rooms.length)

  private final class SummaryAcc:
    private var tempSum = 0d
    private var tempCount = 0
    private var humiditySum = 0d
    private var humidityCount = 0
    private var warmest = Option.empty[RoomValue]
    private var coolest = Option.empty[RoomValue]
    private var live = 0

    def add(room: Room, nowMillis: Double): Unit =
      val freshness = room.freshness(nowMillis)
      if freshness.isLive then live += 1
      if freshness != Freshness.Silent then
        room.value(Gauge.Temperature).foreach(recordTemperature(room, _))
        room.value(Gauge.Humidity).foreach(recordHumidity)

    def build(total: Int): HomeSummary =
      HomeSummary(mean(tempSum, tempCount), mean(humiditySum, humidityCount), warmest, coolest, live, total)

    private def recordTemperature(room: Room, temperature: Double): Unit =
      tempSum += temperature
      tempCount += 1
      if warmest.forall(temperature > _.value) then warmest = Some(RoomValue(room, temperature))
      if coolest.forall(temperature < _.value) then coolest = Some(RoomValue(room, temperature))

    private def recordHumidity(humidity: Double): Unit =
      humiditySum += humidity
      humidityCount += 1

    private def mean(sum: Double, count: Int): Option[Double] = Option.when(count > 0)(sum / count)
