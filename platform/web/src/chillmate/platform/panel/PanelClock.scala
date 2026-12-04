package chillmate.platform.panel

import scala.scalajs.js

object PanelClock:
  val Hour: String = "1h"
  val Day: String = "24h"
  val Week: String = "7d"

  def normalize(raw: Option[String]): String =
    raw match
      case Some(Hour) => Hour
      case Some(Week) => Week
      case _          => Day

  def bounds(window: String, nowMs: Double): (String, String) =
    val startMs = window match
      case Hour => nowMs - 3600000d
      case Week => nowMs - 7d * 86400000d
      case _    => nowMs - 86400000d
    (stamp(startMs), stamp(nowMs))

  def windowLabel(window: String): String =
    window match
      case Hour => "1 hour"
      case Week => "7 days"
      case _    => "24 hours"

  private def stamp(ms: Double): String = new js.Date(ms).toISOString()
