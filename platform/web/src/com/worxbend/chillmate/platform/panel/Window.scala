package com.worxbend.chillmate.platform.panel

/** The time span of a chart. wire is the value in the hash and on the window control. */
private[panel] enum Window(val wire: String, val spanMillis: Double, val label: String):
  case Hour extends Window("1h", WindowSpan.HourMillis, "1 hour")
  case Day extends Window("24h", WindowSpan.DayMillis, "24 hours")
  case Week extends Window("7d", WindowSpan.WeekMillis, "7 days")

private[panel] object Window:
  /** All chart windows in display order. */
  val All: Vector[Window] = values.toVector

  private val ByWire: Map[String, Window] = All.iterator.map(w => w.wire -> w).toMap

  /** An absent or unknown value is 24 hours. */
  def parse(raw: Option[String]): Window =
    raw.flatMap(ByWire.get).getOrElse(Day)

private object WindowSpan:
  val HourMillis: Double = 3600000d
  val DayMillis: Double = 24d * HourMillis
  val WeekMillis: Double = 7d * DayMillis
