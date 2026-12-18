package com.worxbend.chillmate.platform.android.core

import java.time.ZoneId

/** A word under the chart's time axis. fraction is where it sits: 0 at the window's start, 1 at now. */
final case class AxisLabel(fraction: Double, text: String)

/** The chart's time axis. The start is an age, because a clock there reads the same as now
  * on a 24 h window; the middle is a clock time, or a weekday and time on a week.
  */
object ChartAxis:
  def start(window: Window): String =
    window match
      case Window.Hour => "1 h ago"
      case Window.Day  => "24 h ago"
      case Window.Week => "7 d ago"

  def times(domain: PlotDomain, window: Window, zone: ZoneId): Vector[AxisLabel] =
    val middle = domain.startMillis + (domain.endMillis - domain.startMillis) / 2
    Vector(
      AxisLabel(0d, start(window)),
      AxisLabel(0.5d, DisplayText.moment(middle, window, zone)),
      AxisLabel(1d, "now"),
    )

  /** Where each label's left edge goes on an axis width wide: the first starts at 0, the last
    * ends at width, and the others are centred on their place. A label between them that would
    * come within gap of a kept neighbour is left out. The first and last are always kept.
    */
  def place(labels: Vector[AxisLabel], width: Double, measure: String => Double, gap: Double): Vector[(AxisLabel, Double)] =
    if labels.length <= 2 then labels.zipWithIndex.map((label, index) => label -> edge(labels, index, width, measure))
    else
      val last = labels.last
      val lastLeft = width - measure(last.text)
      val first = labels.head -> 0d
      val inner = labels.drop(1).dropRight(1).foldLeft(Vector(first)) { (kept, label) =>
        val size = measure(label.text)
        val left = label.fraction * width - size / 2
        val previousEnd = kept.last._2 + measure(kept.last._1.text)
        if left >= previousEnd + gap && left + size + gap <= lastLeft then kept :+ (label -> left) else kept
      }
      inner :+ (last -> lastLeft)

  private def edge(labels: Vector[AxisLabel], index: Int, width: Double, measure: String => Double): Double =
    if index == 0 then 0d else width - measure(labels(index).text)
