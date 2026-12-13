package com.worxbend.chillmate.platform.panel

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.scalajs.js
import scala.util.Failure
import scala.util.Success
import scala.util.control.NonFatal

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
      case ChartLoad.Pending => true
      case _                 => false

  def canRetry: Boolean =
    load match
      case ChartLoad.Failed(_) => true
      case _                   => false

private[panel] final case class ChartSnapshot(
    selection: DashSelection,
    points: Vector[Point],
    status: LoadStatus,
)

private[panel] enum SelectOutcome(val selectionChanged: Boolean, val stateChanged: Boolean):
  case Unchanged extends SelectOutcome(false, false)
  case Retried extends SelectOutcome(false, true)
  case SelectionChanged extends SelectOutcome(true, true)

private[panel] object SelectOutcome:
  def apply(selectionChanged: Boolean, stateChanged: Boolean): SelectOutcome =
    (selectionChanged, stateChanged) match
      case (true, true)   => SelectionChanged
      case (false, true)  => Retried
      case (false, false) => Unchanged
      case (true, false) =>
        throw new IllegalArgumentException("SelectOutcome cannot have selectionChanged=true and stateChanged=false")

/** Tracks sheet selection transitions, monotonic request IDs, and retry-on-refresh without DOM coupling. */
private[panel] final class SheetTracker(
    initial: DashSelection,
    onChange: () => Unit,
    history: Option[(Room, Gauge, Window, Double) => Future[Either[LoadFailure, Vector[Point]]]] = None,
    clock: () => Double = () => js.Date.now(),
)(using ExecutionContext):
  private val fetchHistory =
    history.getOrElse((room, gauge, window, now) => HomeLoad.history(room, gauge, window, now))
  private val sheetStore = Store(SheetState(initial, ChartLoad.Pending))
  private val sheetRequestId = Store(0L)
  private val lastFeedLoadedAt = Store(Option.empty[Double])

  def selection: DashSelection = sheetStore.state.selection

  def snapshot: ChartSnapshot = sheetStore.state.snapshot

  def openRoom(rooms: Vector[Room]): Option[Room] =
    sheetStore.state.selection.room.flatMap(id => rooms.find(_.id == id))

  def select(next: DashSelection, rooms: Vector[Room]): SelectOutcome =
    val current = sheetStore.state
    if next != current.selection then
      sheetStore.update(_ => SheetState(next, ChartLoad.Pending))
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
    val refreshed = state.loadedAtMillis.exists(at => !lastFeedLoadedAt.state.contains(at))
    if refreshed then lastFeedLoadedAt.update(_ => state.loadedAtMillis)
    openRoom(state.rooms).foreach { room =>
      val current = sheetStore.state
      if current.needsLoad || (refreshed && current.canRetry) then loadSheet(room)
    }

  /** Sends the chart request with a monotonic ID so stale and ABA replies are dropped. */
  private def loadSheet(room: Room): Unit =
    sheetRequestId.update(_ + 1L)
    val requestId = sheetRequestId.state
    val target = sheetStore.state.selection
    sheetStore.update(_.copy(load = ChartLoad.InFlight(requestId)))
    fetchHistory(room, target.gauge, target.window, clock()).onComplete {
      case Success(result)      => finishSheetLoad(requestId, target, result)
      case Failure(NonFatal(_)) => finishSheetLoad(requestId, target, Left(LoadFailure(None)))
      case Failure(_)           => ()
    }

  private def finishSheetLoad(
      requestId: Long,
      target: DashSelection,
      result: Either[LoadFailure, Vector[Point]],
  ): Unit =
    val current = sheetStore.state
    if current.selection == target && current.load == ChartLoad.InFlight(requestId) then
      val nextLoad = result.fold(ChartLoad.Failed(_), ChartLoad.Ready(_))
      sheetStore.update(_.copy(load = nextLoad))
      onChange()

private[panel] object SheetTracker:
  def apply(
      initial: DashSelection,
      onChange: () => Unit,
      history: Option[(Room, Gauge, Window, Double) => Future[Either[LoadFailure, Vector[Point]]]] = None,
      clock: () => Double = () => js.Date.now(),
  )(using ExecutionContext): SheetTracker =
    new SheetTracker(initial, onChange, history, clock)
