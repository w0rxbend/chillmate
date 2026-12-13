package com.worxbend.chillmate.platform.panel

import scala.concurrent.ExecutionContext
import scala.scalajs.js

private[panel] enum ChartLoad:
  case Pending
  case InFlight(requestId: Long)
  case Ready(points: Vector[Point])
  case Failed(failure: LoadFailure)

/** The open sheet's chart lifecycle state. */
private[panel] final case class SheetState(selection: DashSelection, load: ChartLoad):
  def snapshot: ChartSnapshot =
    load match
      case ChartLoad.Pending | ChartLoad.InFlight(_) =>
        ChartSnapshot(selection, Vector.empty, LoadStatus.Loading)
      case ChartLoad.Ready(points) =>
        ChartSnapshot(selection, points, LoadStatus.Ready)
      case ChartLoad.Failed(failure) =>
        ChartSnapshot(selection, Vector.empty, LoadStatus.Failed(failure))

  def needsLoad: Boolean =
    load match
      case ChartLoad.Pending                                                => true
      case ChartLoad.InFlight(_) | ChartLoad.Ready(_) | ChartLoad.Failed(_) => false

  def canRetry: Boolean =
    load match
      case ChartLoad.Failed(_)                                              => true
      case ChartLoad.Pending | ChartLoad.InFlight(_) | ChartLoad.Ready(_)   => false

private[panel] final case class ChartSnapshot(
    selection: DashSelection,
    points: Vector[Point],
    status: LoadStatus,
)

private[panel] enum SelectOutcome:
  case Unchanged
  case Retried
  case SelectionChanged

/** Tracks sheet selection transitions, monotonic request IDs, and retry-on-refresh without DOM coupling. */
private[panel] final class SheetTracker(
    initial: DashSelection,
    onChange: () => Unit,
    history: Option[HistoryLoader] = None,
    clock: () => Double = () => js.Date.now(),
)(using ExecutionContext):
  private final case class TrackerState(
      sheet: SheetState,
      requestId: Long,
      lastFeedLoadedAt: Option[Double],
  ):
    def withSelection(next: DashSelection): TrackerState =
      copy(sheet = SheetState(next, ChartLoad.Pending))

    def withFeedLoadedAt(loadedAt: Option[Double]): TrackerState =
      copy(lastFeedLoadedAt = loadedAt)

    def beginLoad: TrackerState =
      val nextId = requestId + 1L
      copy(sheet = sheet.copy(load = ChartLoad.InFlight(nextId)), requestId = nextId)

    def finishLoad(id: Long, target: DashSelection, outcome: Either[LoadFailure, Vector[Point]]): Option[TrackerState] =
      Option.when(sheet.selection == target && sheet.load == ChartLoad.InFlight(id)) {
        val nextLoad = outcome.fold(ChartLoad.Failed(_), ChartLoad.Ready(_))
        copy(sheet = sheet.copy(load = nextLoad))
      }

    def onStop: TrackerState =
      val nextLoad = sheet.load match
        case ChartLoad.InFlight(_)                                        => ChartLoad.Pending
        case ChartLoad.Pending | ChartLoad.Ready(_) | ChartLoad.Failed(_) => sheet.load
      copy(sheet = sheet.copy(load = nextLoad), requestId = requestId + 1L)

    def onReset(nextSelection: DashSelection): TrackerState =
      TrackerState(SheetState(nextSelection, ChartLoad.Pending), requestId + 1L, None)

  private val fetchHistory: HistoryLoader =
    history.getOrElse((room, gauge, window, now) => HomeLoad.history(room, gauge, window, now))
  private val store = Store(TrackerState(SheetState(initial, ChartLoad.Pending), 0L, None))

  def selection: DashSelection = store.state.sheet.selection

  def snapshot: ChartSnapshot = store.state.sheet.snapshot

  def openRoom(rooms: Vector[Room]): Option[Room] =
    store.state.sheet.selection.room.flatMap(id => rooms.find(_.id == id))

  def select(next: DashSelection, rooms: Vector[Room]): SelectOutcome =
    val current = store.state.sheet
    if next != current.selection then
      store.update(_.withSelection(next))
      openRoom(rooms).foreach(loadSheet)
      SelectOutcome.SelectionChanged
    else if next.room.isDefined && current.canRetry then
      openRoom(rooms) match
        case Some(room) =>
          loadSheet(room)
          SelectOutcome.Retried
        case None => SelectOutcome.Unchanged
    else SelectOutcome.Unchanged

  def onFeed(state: FeedState): Unit =
    val refreshed = state.loadedAtMillis.exists(at => !store.state.lastFeedLoadedAt.contains(at))
    if refreshed then store.update(_.withFeedLoadedAt(state.loadedAtMillis))
    openRoom(state.rooms).foreach { room =>
      val current = store.state.sheet
      if current.needsLoad || (refreshed && current.canRetry) then loadSheet(room)
    }

  /** Invalidates any in-flight chart request so late replies after stop are dropped. */
  def stop(): Unit = store.update(_.onStop)

  /** Resets selection, load state, and feed refresh tracking for a fresh start cycle. */
  def reset(selection: DashSelection): Unit = store.update(_.onReset(selection))

  /** Sends the chart request with a monotonic ID so stale and ABA replies are dropped. */
  private def loadSheet(room: Room): Unit =
    store.update(_.beginLoad)
    val current = store.state
    val requestId = current.requestId
    val target = current.sheet.selection
    HomeLoad.onResult(fetchHistory(room, target.gauge, target.window, clock()))(
      finishSheetLoad(requestId, target, _)
    )

  private def finishSheetLoad(
      requestId: Long,
      target: DashSelection,
      outcome: Either[LoadFailure, Vector[Point]],
  ): Unit =
    store.state.finishLoad(requestId, target, outcome).foreach { nextState =>
      store.update(_ => nextState)
      onChange()
    }

private[panel] object SheetTracker:
  def apply(
      initial: DashSelection,
      onChange: () => Unit,
      history: Option[HistoryLoader] = None,
      clock: () => Double = () => js.Date.now(),
  )(using ExecutionContext): SheetTracker =
    new SheetTracker(initial, onChange, history, clock)
