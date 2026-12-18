package com.worxbend.chillmate.platform.android.core

/** The time span of a chart. wire is the button text; staleAfterMillis is how old a loaded chart may get. */
enum Window(val wire: String, val label: String, val spanMillis: Long, val staleAfterMillis: Long):
  case Hour extends Window("1h", "1 hour", WindowSpan.HourMillis, WindowSpan.MinuteMillis)
  case Day extends Window("24h", "24 hours", WindowSpan.DayMillis, 5L * WindowSpan.MinuteMillis)
  case Week extends Window("7d", "7 days", 7L * WindowSpan.DayMillis, 30L * WindowSpan.MinuteMillis)

object Window:
  private val ByWire: Map[String, Window] = values.iterator.map(window => window.wire -> window).toMap

  /** An absent or unknown value is 24 hours. */
  def parse(raw: Option[String]): Window = raw.flatMap(ByWire.get).getOrElse(Day)

/** Kept apart from Window so the spans exist before the enum cases are built. */
private object WindowSpan:
  val MinuteMillis: Long = 60000L
  val HourMillis: Long = 60L * MinuteMillis
  val DayMillis: Long = 24L * HourMillis
