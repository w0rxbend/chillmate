package com.worxbend.chillmate.platform.panel

import scala.scalajs.js

/** Words and colours that depend only on their input. */
private[panel] object DisplayText:
  private val Days: Vector[String] =
    Vector("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")
  private val Months: Vector[String] = Vector(
    "January",
    "February",
    "March",
    "April",
    "May",
    "June",
    "July",
    "August",
    "September",
    "October",
    "November",
    "December",
  )

  /** Validated dark-surface categorical slots, in fixed order. Green is left out so it never
    * reads as a status. A seventh room and later get the neutral, never a cycled hue.
    */
  private val Accents: Vector[String] = Vector("#338ced", "#e76624", "#00a888", "#d28e05", "#e24d8b", "#9887ef")
  private val NeutralAccent: String = "#8e8a99"

  def accent(index: Int): String = Accents.lift(index).getOrElse(NeutralAccent)

  /** living-room becomes Living room. */
  def roomName(raw: String): String =
    val words = raw.replace('-', ' ').replace('_', ' ').trim
    words.headOption.fold(raw)(first => s"${first.toUpper}${words.drop(1)}")

  def clock(date: js.Date): String =
    if date.getTime().isNaN then ""
    else f"${date.getHours().toInt}%02d:${date.getMinutes().toInt}%02d"

  /** A clock time for a short window, a day and a time for a week. */
  def moment(atMillis: Double, window: Window): String =
    val date = new js.Date(atMillis)
    val time = clock(date)
    window match
      case Window.Week => s"${shortWeekday(date)} $time".trim
      case Window.Hour => time
      case Window.Day  => time

  def shortWeekday(date: js.Date): String = weekdayName(date).take(3)

  def day(date: js.Date): String =
    if date.getTime().isNaN then ""
    else
      val weekday = weekdayName(date)
      val month = Months.lift(date.getMonth().toInt).getOrElse("")
      s"$weekday ${date.getDate().toInt} $month".trim

  private def weekdayName(date: js.Date): String =
    if date.getTime().isNaN then "" else Days.lift(date.getDay().toInt).getOrElse("")
