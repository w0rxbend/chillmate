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
    if words.isEmpty then raw else words.head.toUpper.toString + words.tail

  def clock(date: js.Date): String = f"${date.getHours().toInt}%02d:${date.getMinutes().toInt}%02d"

  def day(date: js.Date): String =
    s"${Days(date.getDay().toInt)} ${date.getDate().toInt} ${Months(date.getMonth().toInt)}"
