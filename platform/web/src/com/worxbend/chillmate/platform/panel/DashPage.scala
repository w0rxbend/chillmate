package com.worxbend.chillmate.platform.panel

import org.scalajs.dom
import scala.concurrent.ExecutionContext
import scala.scalajs.js
import scala.util.control.NonFatal

/** The dialog and its two slots: live holds the header and rings, chart the controls and chart. */
private[panel] final case class SheetSlots(dialog: dom.html.Dialog, live: dom.Element, chart: dom.Element)

/** The interactive page: room cards that open a sheet with rings and a chart.
  * The open room, gauge, and window live in the location hash, so a link reopens the same sheet.
  * The chart slot repaints only when its state changes, so a refresh keeps hover and the table open.
  */
private[panel] final class DashPage(
    shell: PageShell,
    sheet: SheetSlots,
    rooms: Option[RoomsLoader] = None,
    history: Option[HistoryLoader] = None,
)(using ExecutionContext):
  private val paintedChart = Store(Option.empty[ChartSnapshot])
  private val started = Store(false)
  private val closingProgrammatically = Store(false)
  private val tracker = SheetTracker(
    PanelHash.read(dom.window.location.hash),
    () => if started.state then paint(),
    history = history,
  )
  private val feed = HomeFeed(onFeedChange, FeedRuntime(rooms = rooms, history = history))
  private val chartActions = ChartActions(
    gauge => choose(tracker.selection.copy(gauge = gauge)),
    window => choose(tracker.selection.copy(window = window)),
  )
  private val onClose: js.Function1[dom.Event, Unit] = _ =>
    if closingProgrammatically.state then closingProgrammatically.update(_ => false)
    else if !sheet.dialog.open then closeSheet()
  private val onBackdropClick: js.Function1[dom.MouseEvent, Unit] = event => closeOnBackdrop(event)
  private val onHash: js.Function1[dom.Event, Unit] = _ => onHashChange()

  def start(): Unit =
    if !started.state then
      started.update(_ => true)
      tracker.reset(PanelHash.read(dom.window.location.hash))
      sheet.dialog.addEventListener("close", onClose)
      sheet.dialog.addEventListener("click", onBackdropClick)
      dom.window.addEventListener("hashchange", onHash)
      feed.start()

  def stop(): Unit =
    if started.state then
      started.update(_ => false)
      sheet.dialog.removeEventListener("close", onClose)
      sheet.dialog.removeEventListener("click", onBackdropClick)
      dom.window.removeEventListener("hashchange", onHash)
      paintedChart.update(_ => None)
      tracker.stop()
      feed.stop()
      if sheet.dialog.open then closeDialogProgrammatically()

  /** A pointer click outside the dialog box landed on the backdrop; ignore dialog padding and keyboard clicks. */
  private def closeOnBackdrop(event: dom.MouseEvent): Unit =
    if event.target == sheet.dialog then
      val rect = sheet.dialog.getBoundingClientRect()
      val box = DashPage.DialogBox(rect.left, rect.right, rect.top, rect.bottom)
      if DashPage.isOutsideDialog(event.detail, event.clientX, event.clientY, box) then closeSheet()

  /** Synchronously clears selection and hash before closing so microtasks cannot snap the dialog back open. */
  private def closeSheet(): Unit =
    choose(tracker.selection.copy(room = None))

  private def onHashChange(): Unit =
    tracker.select(PanelHash.read(dom.window.location.hash), feed.state.rooms) match
      case SelectOutcome.Unchanged                                => ()
      case SelectOutcome.Retried | SelectOutcome.SelectionChanged => paint()

  private def choose(selection: DashSelection): Unit =
    tracker.select(selection, feed.state.rooms) match
      case SelectOutcome.Unchanged => ()
      case SelectOutcome.Retried   => paint()
      case SelectOutcome.SelectionChanged =>
        dom.window.history.replaceState(js.Object(), "", PanelHash.write(selection))
        paint()

  private def onFeedChange(state: FeedState): Unit =
    if started.state then
      tracker.onFeed(state)
      paint()

  private def paint(): Unit =
    if started.state then
      val state = feed.state
      shell.paintFrame(state)
      Html.replace(shell.rooms, state.cards.map(card => RoomCard.button(card, () => pick(card.room.id)))*)
      tracker.openRoom(state.rooms) match
        case Some(room) => paintSheet(state, room)
        case None =>
          paintedChart.update(_ => None)
          if sheet.dialog.open then closeDialogProgrammatically()

  private def closeDialogProgrammatically(): Unit =
    closingProgrammatically.update(_ => true)
    try sheet.dialog.close()
    catch
      case NonFatal(error) =>
        closingProgrammatically.update(_ => false)
        throw error

  private def pick(id: RoomId): Unit = choose(tracker.selection.copy(room = Some(id)))

  private def paintSheet(state: FeedState, room: Room): Unit =
    val snapshot = tracker.snapshot
    val accent = state.accentOf(room.id)
    sheet.dialog.setAttribute("style", s"--accent: $accent")
    Html.replace(sheet.live, DetailView.live(room, state.nowMillis, () => closeSheet())*)
    if !paintedChart.state.contains(snapshot) then
      Html.replace(sheet.chart, DetailView.chart(snapshot, state.nowMillis, chartActions)*)
      paintedChart.update(_ => Some(snapshot))
    if !sheet.dialog.open then
      closingProgrammatically.update(_ => false)
      sheet.dialog.showModal()

private[panel] object DashPage:
  private[panel] final case class DialogBox(left: Double, right: Double, top: Double, bottom: Double):
    def contains(x: Double, y: Double): Boolean =
      x >= left && x <= right && y >= top && y <= bottom

  /** True only for pointer clicks whose coordinates fall strictly outside the dialog border box. */
  private[panel] def isOutsideDialog(detail: Double, clientX: Double, clientY: Double, box: DialogBox): Boolean =
    detail != 0d && !box.contains(clientX, clientY)
