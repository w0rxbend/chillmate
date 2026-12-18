package com.worxbend.chillmate.platform.android.core

import java.text.BreakIterator
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/** Words that depend only on their input. Times are written in the zone given, the phone's own. */
object DisplayText:
  private val Weekdays: Vector[String] = Vector("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

  /** living-room becomes Living room, as on the web panel. */
  def roomName(raw: String): String =
    val words = Option(raw).getOrElse("").replace('-', ' ').replace('_', ' ').trim
    words.headOption.fold(Option(raw).getOrElse(""))(first => s"${first.toUpper}${words.drop(1)}")

  /** The first character a person sees, for a card's badge: a whole emoji or accented letter, never
    * half of one. Its first code point is put in title case; the marks that follow it are kept.
    */
  def initial(name: String): String =
    val text = Option(name).getOrElse("")
    if text.isEmpty then ""
    else
      val breaks = BreakIterator.getCharacterInstance(Locale.ROOT)
      breaks.setText(text)
      val end = breaks.next()
      val first = text.substring(0, if end == BreakIterator.DONE then text.length else end)
      val lead = first.codePointAt(0)
      String(Character.toChars(Character.toTitleCase(lead))) + first.substring(Character.charCount(lead))

  /** 24-hour clock, such as 07:05, in ASCII digits whatever the phone's locale, as on the web panel. */
  def clock(atMillis: Long, zone: ZoneId): String =
    val time = at(atMillis, zone)
    "%02d:%02d".formatLocal(Locale.ROOT, time.getHour, time.getMinute)

  /** A clock time for a short window, a weekday and a time for a week. */
  def moment(atMillis: Long, window: Window, zone: ZoneId): String =
    window match
      case Window.Week => s"${weekday(atMillis, zone)} ${clock(atMillis, zone)}"
      case Window.Hour | Window.Day => clock(atMillis, zone)

  def weekday(atMillis: Long, zone: ZoneId): String =
    Weekdays(at(atMillis, zone).getDayOfWeek.getValue - 1)

  private def at(atMillis: Long, zone: ZoneId): ZonedDateTime =
    ZonedDateTime.ofInstant(Instant.ofEpochMilli(atMillis), zone)
