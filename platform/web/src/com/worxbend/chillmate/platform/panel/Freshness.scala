package com.worxbend.chillmate.platform.panel

/** How recently the hub heard a sensor. css is the class the page styles. */
private[panel] enum Freshness(val css: String):
  case Live extends Freshness("live")
  case Late extends Freshness("late")
  case Silent extends Freshness("silent")
  case Unknown extends Freshness("unknown")

  def isLive: Boolean = this == Live

private[panel] object Freshness:
  val LiveSeconds: Double = 300d
  val LateSeconds: Double = 1800d

  def of(silentSeconds: Option[Double]): Freshness =
    silentSeconds match
      case None                                    => Unknown
      case Some(seconds) if !seconds.isFinite      => Unknown
      case Some(seconds) if seconds <= LiveSeconds => Live
      case Some(seconds) if seconds <= LateSeconds => Late
      case Some(_)                                 => Silent

  /** The words beside the dot on a card. */
  def text(silentSeconds: Option[Double]): String =
    of(silentSeconds) match
      case Live    => "Live"
      case Late    => silentSeconds.fold("")(GaugeText.elapsed)
      case Silent  => silentSeconds.fold("No signal")(seconds => s"No signal, ${GaugeText.elapsed(seconds)}")
      case Unknown => "No readings yet"
