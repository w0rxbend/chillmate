package com.worxbend.chillmate.platform.android.core

/** How recently the hub heard a sensor. Amber after 5 minutes, red after 30, as on the web panel. */
enum Freshness:
  case Live, Late, Silent, Unknown

object Freshness:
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
