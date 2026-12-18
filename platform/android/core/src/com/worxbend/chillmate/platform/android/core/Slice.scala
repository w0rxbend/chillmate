package com.worxbend.chillmate.platform.android.core

/** A part of a history window. interval_start is inclusive and interval_end exclusive.
  * endMillis None leaves the end open, so samples stamped after the phone's clock still come back.
  */
final case class Slice(startMillis: Long, endMillis: Option[Long])

object Slice:
  val MaxMillis: Long = 24L * 60L * 60000L

  /** The window ending now cut into slices of at most a day, newest first. The newest has no end. */
  def newestFirst(window: Window, nowMillis: Long): Vector[Slice] =
    val start = nowMillis - window.spanMillis
    val count = ((window.spanMillis + MaxMillis - 1L) / MaxMillis).toInt
    Vector.tabulate(count) { index =>
      val end = nowMillis - index * MaxMillis
      Slice(math.max(start, end - MaxMillis), Option.when(index > 0)(end))
    }
