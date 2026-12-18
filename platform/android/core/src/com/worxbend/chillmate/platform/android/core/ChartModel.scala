package com.worxbend.chillmate.platform.android.core

/** One chart: which room, which gauge, over which window. */
final case class ChartKey(room: RoomId, gauge: Gauge, window: Window)

enum ChartLoad:
  case Idle
  case Loading(requestId: Long)
  case Ready(points: Vector[Point], loadedAtMillis: Long)
  case Failed(failure: LoadFailure)

/** What the chart area shows. points stay on screen while a newer load runs. */
final case class ChartSnapshot(points: Vector[Point], status: LoadStatus)

/** The open chart as values. requestId goes up with every load, so a late reply is dropped.
  * watched is true while a screen that draws the chart is started. Only then does the chart load.
  */
final case class ChartModel(
    key: Option[ChartKey],
    load: ChartLoad,
    shown: Vector[Point],
    requestId: Long,
    watched: Boolean,
):
  /** A new key forgets the old points; the same key keeps everything. */
  def select(next: ChartKey): ChartModel =
    if key.contains(next) then this else ChartModel(Some(next), ChartLoad.Idle, Vector.empty, requestId + 1, watched)

  /** A hidden chart keeps its key and points, so its screen shows them again on return. */
  def watchedBy(screen: Boolean): ChartModel = copy(watched = screen)

  /** True when the chart is on screen and has never loaded, failed, or is older than its window allows.
    * A load stamped after now means the clock went back, so its age is unknown: it reloads, as the feed does.
    * force is a person asking for a refresh.
    */
  def needsLoad(nowMillis: Long, force: Boolean): Boolean =
    watched && key.isDefined && (load match
      case ChartLoad.Idle | ChartLoad.Failed(_) => true
      case ChartLoad.Loading(_)                 => false
      case ChartLoad.Ready(_, at) =>
        force || nowMillis < at || key.exists(k => nowMillis - at >= k.window.staleAfterMillis)
    )

  /** Forgets the chart. The request count goes on, so a late reply is still dropped. */
  def clear: ChartModel = ChartModel(None, ChartLoad.Idle, Vector.empty, requestId + 1, watched)

  def begin: (ChartModel, Long) =
    val id = requestId + 1
    (copy(load = ChartLoad.Loading(id), requestId = id), id)

  /** Applies a reply when it is for the current key and the newest request. */
  def finish(id: Long, outcome: Either[LoadFailure, Vector[Point]], nowMillis: Long): ChartModel =
    if load != ChartLoad.Loading(id) then this
    else
      outcome match
        case Right(points) => copy(load = ChartLoad.Ready(points, nowMillis), shown = points)
        case Left(failure) => copy(load = ChartLoad.Failed(failure))

  def snapshot: ChartSnapshot =
    load match
      case ChartLoad.Idle | ChartLoad.Loading(_) => ChartSnapshot(shown, LoadStatus.Loading)
      case ChartLoad.Ready(points, _)            => ChartSnapshot(points, LoadStatus.Ready)
      case ChartLoad.Failed(failure)             => ChartSnapshot(shown, LoadStatus.Failed(failure))

object ChartModel:
  val Empty: ChartModel = ChartModel(None, ChartLoad.Idle, Vector.empty, 0L, watched = false)
