package com.worxbend.chillmate.platform.panel

import org.scalajs.dom
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.scalajs.js

/** The dialog and its two slots: live holds the header and rings, chart the controls and chart. */
private[panel] final case class SheetSlots(dialog: dom.html.Dialog, live: dom.Element, chart: dom.Element)

/** The interactive page: room cards that open a sheet with rings and a chart.
  * The open room, gauge, and window live in the location hash, so a link reopens the same sheet.
  * The chart slot repaints only when its state changes, so a refresh keeps hover and the table open.
  */
private[panel] final class DashPage(shell: PageShell, sheet: SheetSlots)(using ExecutionContext):
  private val tracker = DashPage.SheetTracker(
    PanelHash.read(dom.window.location.hash),
    () => paint(),
  )
  private val paintedChart = Store(Option.empty[DashPage.ChartSnapshot])
  private val started = Store(false)
  private val feed = HomeFeed(onFeedChange)
  private val actions = DetailActions(
    gauge => choose(tracker.selection.copy(gauge = gauge)),
    window => choose(tracker.selection.copy(window = window)),
    () => sheet.dialog.close(),
  )

  def start(): Unit =
    if !started.state then
      started.update(_ => true)
      sheet.dialog.addEventListener("close", (_: dom.Event) => choose(tracker.selection.copy(room = None)))
      sheet.dialog.addEventListener("click", (event: dom.MouseEvent) => closeOnBackdrop(event))
      dom.window.addEventListener("hashchange", (_: dom.Event) => onHashChange())
      feed.start()

  /** A pointer click outside the dialog box landed on the backdrop; ignore dialog padding and keyboard clicks. */
  private def closeOnBackdrop(event: dom.MouseEvent): Unit =
    if event.target == sheet.dialog then
      val rect = sheet.dialog.getBoundingClientRect()
      val box = DashPage.DialogBox(rect.left, rect.right, rect.top, rect.bottom)
      if DashPage.isOutsideDialog(event.detail, event.clientX, event.clientY, box) then sheet.dialog.close()

  private def onHashChange(): Unit =
    val outcome = tracker.select(PanelHash.read(dom.window.location.hash), feed.state.rooms)
    if outcome.stateChanged then paint()

  private def choose(selection: DashSelection): Unit =
    val outcome = tracker.select(selection, feed.state.rooms)
    if outcome.selectionChanged then
      dom.window.history.replaceState(js.Object(), "", PanelHash.write(selection))
    if outcome.stateChanged then paint()

  private def onFeedChange(state: FeedState): Unit =
    tracker.onFeed(state)
    paint()

  private def paint(): Unit =
    val state = feed.state
    shell.paintFrame(state)
    Html.replace(shell.rooms, state.cards.map(card => RoomCard.button(card, () => pick(card.room.id)))*)
    tracker.openRoom(state.rooms) match
      case Some(room) => paintSheet(state, room)
      case None =>
        paintedChart.update(_ => None)
        if sheet.dialog.open then sheet.dialog.close()

  private def pick(id: RoomId): Unit = choose(tracker.selection.copy(room = Some(id)))

  private def paintSheet(state: FeedState, room: Room): Unit =
    val snapshot = tracker.snapshot
    val accent = state.accentOf(room.id)
    val data = DetailData(room, snapshot.selection, snapshot.points, snapshot.status, state.nowMillis)
    sheet.dialog.setAttribute("style", s"--accent: $accent")
    Html.replace(sheet.live, DetailView.live(data, actions)*)
    if !paintedChart.state.contains(snapshot) then
      Html.replace(sheet.chart, DetailView.chart(data, actions)*)
      paintedChart.update(_ => Some(snapshot))
    if !sheet.dialog.open then sheet.dialog.showModal()

private[panel] object DashPage:
  private enum ChartLoad:
    case Pending
    case InFlight(requestId: Long)
    case Ready(points: Vector[Point])
    case Failed(failure: LoadFailure)

  /** The open sheet's chart lifecycle state, private to DashPage. */
  private final case class SheetState(selection: DashSelection, load: ChartLoad):
    def snapshot: ChartSnapshot =
      load match
        case ChartLoad.Pending | ChartLoad.InFlight(_) => ChartSnapshot(selection, Vector.empty, LoadStatus.Loading)
        case ChartLoad.Ready(points)                   => ChartSnapshot(selection, points, LoadStatus.Ready)
        case ChartLoad.Failed(failure)                 => ChartSnapshot(selection, Vector.empty, LoadStatus.Failed(failure))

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

  private[panel] final case class SelectOutcome(selectionChanged: Boolean, stateChanged: Boolean)

  private[panel] final case class DialogBox(left: Double, right: Double, top: Double, bottom: Double):
    def contains(x: Double, y: Double): Boolean =
      x >= left && x <= right && y >= top && y <= bottom

  /** True only for pointer clicks whose coordinates fall strictly outside the dialog border box. */
  private[panel] def isOutsideDialog(detail: Double, clientX: Double, clientY: Double, box: DialogBox): Boolean =
    detail != 0d && !box.contains(clientX, clientY)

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
        SelectOutcome(selectionChanged = true, stateChanged = true)
      else if next.room.isDefined && current.canRetry then
        openRoom(rooms) match
          case Some(room) =>
            loadSheet(room)
            SelectOutcome(selectionChanged = false, stateChanged = true)
          case None => SelectOutcome(selectionChanged = false, stateChanged = false)
      else SelectOutcome(selectionChanged = false, stateChanged = false)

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
      fetchHistory(room, target.gauge, target.window, clock()).foreach { result =>
        val current = sheetStore.state
        if current.selection == target && current.load == ChartLoad.InFlight(requestId) then
          val nextLoad = result.fold(ChartLoad.Failed(_), ChartLoad.Ready(_))
          sheetStore.update(_.copy(load = nextLoad))
          onChange()
      }
