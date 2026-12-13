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

  private final case class RunningMean(sum: Double, count: Int):
    def add(value: Double): RunningMean = RunningMean(sum + value, count + 1)

    def average: Option[Double] = Option.when(count > 0)(sum / count)

  private object RunningMean:
    val Empty: RunningMean = RunningMean(0d, 0)

  private final case class SummaryAcc(
      temperature: RunningMean,
      humidity: RunningMean,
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
      HomeSummary(temperature.average, humidity.average, warmest, coolest, live, total)

    private def recordTemperature(room: Room, reading: Double): SummaryAcc =
      if !reading.isFinite then this
      else
        copy(
          temperature = temperature.add(reading),
          warmest = if warmest.forall(reading > _.value) then Some(RoomValue(room, reading)) else warmest,
          coolest = if coolest.forall(reading < _.value) then Some(RoomValue(room, reading)) else coolest,
        )

    private def recordHumidity(reading: Double): SummaryAcc =
      if !reading.isFinite then this
      else copy(humidity = humidity.add(reading))

  private object SummaryAcc:
    val Empty: SummaryAcc = SummaryAcc(RunningMean.Empty, RunningMean.Empty, None, None, 0)
