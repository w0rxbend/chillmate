package com.worxbend.chillmate.platform.android.core

/** The words on the sensor screen that depend on the rooms feed and the open chart. */
object DetailText:
  val Loading: String = "Loading"
  val Gone: String = "This sensor is no longer reported"

  /** The line under the title, and its colour. A sensor missing from the list says why: the first
    * load is still running, it failed before any rooms loaded, or the sensor has left the list.
    */
  def heard(room: Option[Room], state: FeedState, nowMillis: Long): (String, Int) =
    room match
      case Some(found) =>
        val freshness = found.freshness(nowMillis)
        val colour = if freshness == Freshness.Live then Palette.Muted else Palette.freshness(freshness)
        (CardText.heard(found, nowMillis), colour)
      case None =>
        (state.loadedAtMillis, state.status) match
          case (None, LoadStatus.Failed(failure)) => (s"Not loaded: ${StatusText.short(failure)}", Palette.Silent)
          case (None, _)                          => (Loading, Palette.Muted)
          case (Some(_), _)                       => (Gone, Palette.Muted)

  /** The note under the chart: loading, failed, or no samples. Empty while a chart is drawn. */
  def note(snapshot: ChartSnapshot): String =
    snapshot.status match
      case LoadStatus.Failed(failure)                    => s"The history did not load: ${StatusText.short(failure)}."
      case LoadStatus.Loading if snapshot.points.isEmpty => "Loading the history."
      case LoadStatus.Ready if snapshot.points.isEmpty   => "No samples in this window yet."
      case LoadStatus.Loading | LoadStatus.Ready         => ""
