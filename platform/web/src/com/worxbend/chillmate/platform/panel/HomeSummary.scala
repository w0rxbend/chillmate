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
    rooms
      .foldLeft(SummaryAcc.Empty)((acc, room) => acc.add(room, nowMillis))
      .build(rooms.length)

  private final case class SummaryAcc(
      tempSum: Double,
      tempCount: Int,
      humiditySum: Double,
      humidityCount: Int,
      warmest: Option[RoomValue],
      coolest: Option[RoomValue],
      live: Int,
  ):
    def add(room: Room, nowMillis: Double): SummaryAcc =
      val freshness = room.freshness(nowMillis)
      val withLive = if freshness.isLive then copy(live = live + 1) else this
      if freshness == Freshness.Silent then withLive
      else
        val withTemp = room.value(Gauge.Temperature).fold(withLive)(withLive.recordTemperature(room, _))
        room.value(Gauge.Humidity).fold(withTemp)(withTemp.recordHumidity)

    def build(total: Int): HomeSummary =
      HomeSummary(mean(tempSum, tempCount), mean(humiditySum, humidityCount), warmest, coolest, live, total)

    private def recordTemperature(room: Room, temperature: Double): SummaryAcc =
      copy(
        tempSum = tempSum + temperature,
        tempCount = tempCount + 1,
        warmest = if warmest.forall(temperature > _.value) then Some(RoomValue(room, temperature)) else warmest,
        coolest = if coolest.forall(temperature < _.value) then Some(RoomValue(room, temperature)) else coolest,
      )

    private def recordHumidity(humidity: Double): SummaryAcc =
      copy(humiditySum = humiditySum + humidity, humidityCount = humidityCount + 1)

    private def mean(sum: Double, count: Int): Option[Double] = Option.when(count > 0)(sum / count)

  private object SummaryAcc:
    val Empty: SummaryAcc = SummaryAcc(0d, 0, 0d, 0, None, None, 0)
