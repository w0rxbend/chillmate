package com.worxbend.chillmate.platform.panel

import org.scalajs.dom
import scala.concurrent.ExecutionContext
import scala.scalajs.js
import scala.util.control.NonFatal

/** The dialog and its two slots: live holds the header and rings, chart the controls and chart. */
private[panel] final case class SheetSlots(dialog: dom.html.Dialog, live: dom.Element, chart: dom.Element)

private[panel] object SheetSlots:
  /** None when the page lacks a dialog or sheet slot, so a broken page does nothing instead of throwing. */
  def find(): Option[SheetSlots] =
    for
      dialog <- Option(dom.document.getElementById("sheet")).collect { case found: dom.html.Dialog => found }
      live <- Option(dom.document.getElementById("sheet-live"))
      chart <- Option(dom.document.getElementById("sheet-chart"))
    yield SheetSlots(dialog, live, chart)

/** The interactive page: room cards that open a sheet with rings and a chart.
  * The open room, gauge, and window live in the location hash, so a link reopens the same sheet.
  * The chart slot repaints only when its state changes, so a refresh keeps hover and the table open.
  */
private[panel] final class DashPage(
    shell: PageShell,
    sheet: SheetSlots,
    rooms: Option[RoomsLoader] = None,
    history: Option[HistoryLoader] = None,
    clock: () => Double = () => js.Date.now(),
)(using ExecutionContext):
  import DashPage.PageState

  private val page = Store[PageState](PageState.Stopped)
  private val tracker = SheetTracker(
    DashSelection(None, Gauge.Temperature, Window.Day),
    () => paintSheetSlot(),
    history = history,
    clock = clock,
  )
  private val feed = HomeFeed(onFeedChange, FeedRuntime(rooms = rooms, history = history, clock = clock))
  private val chartActions = ChartActions(
    gauge => choose(tracker.selection.copy(gauge = gauge)),
    window => choose(tracker.selection.copy(window = window)),
  )
  private val onClose: js.Function1[dom.Event, Unit] = _ =>
    page.state match
      case PageState.Running(_, true) if !sheet.dialog.open =>
        updateRunning(_.copy(dialogOpen = false))
        closeSheet()
      case _ => ()
  private val onCancel: js.Function1[dom.Event, Unit] = event =>
    if isRunning then
      event.preventDefault()
      closeSheet()
  private val onBackdropClick: js.Function1[dom.MouseEvent, Unit] = event => closeOnBackdrop(event)
  private val onHash: js.Function1[dom.Event, Unit] = _ => onHashChange()

  def start(): Unit =
    if !isRunning then
      page.update(_ => PageState.Running(paintedChart = None, dialogOpen = false))
      try
        tracker.reset(PanelHash.read(dom.window.location.hash))
        sheet.dialog.addEventListener("close", onClose)
        sheet.dialog.addEventListener("cancel", onCancel)
        sheet.dialog.addEventListener("click", onBackdropClick)
        dom.window.addEventListener("hashchange", onHash)
        feed.start()
      catch
        case NonFatal(error) =>
          try stop()
          catch case NonFatal(cleanup) => if cleanup ne error then error.addSuppressed(cleanup)
          throw error

  def stop(): Unit =
    if isRunning then
      page.update(_ => PageState.Stopped)
      val steps = Vector[() => Unit](
        () => sheet.dialog.removeEventListener("close", onClose),
        () => sheet.dialog.removeEventListener("cancel", onCancel),
        () => sheet.dialog.removeEventListener("click", onBackdropClick),
        () => dom.window.removeEventListener("hashchange", onHash),
        () => tracker.stop(),
        () => feed.stop(),
        () => if sheet.dialog.open then sheet.dialog.close(),
      )
      steps
        .foldLeft(Option.empty[Throwable])((first, step) => mergeFailure(first, runCleanupStep(step)))
        .foreach(throw _)

  private def runCleanupStep(step: () => Unit): Option[Throwable] =
    try
      step()
      None
    catch case NonFatal(error) => Some(error)

  private def mergeFailure(first: Option[Throwable], next: Option[Throwable]): Option[Throwable] =
    (first, next) match
      case (Some(primary), Some(cleanup)) =>
        if cleanup ne primary then primary.addSuppressed(cleanup)
        Some(primary)
      case (Some(_), None) => first
      case (None, nextErr) => nextErr

  private def isRunning: Boolean =
    page.state match
      case _: PageState.Running => true
      case PageState.Stopped    => false

  private def updateRunning(step: PageState.Running => PageState.Running): Unit =
    page.update {
      case running: PageState.Running => step(running)
      case PageState.Stopped          => PageState.Stopped
    }

  /** A pointer click outside the dialog box landed on the backdrop; ignore dialog padding and keyboard clicks. */
  private def closeOnBackdrop(event: dom.MouseEvent): Unit =
    if isRunning && event.target == sheet.dialog then
      val rect = sheet.dialog.getBoundingClientRect()
      val box = DashPage.DialogBox(rect.left, rect.right, rect.top, rect.bottom)
      if DashPage.isOutsideDialog(event.detail, event.clientX, event.clientY, box) then closeSheet()

  /** Synchronously clears selection and hash before closing so microtasks cannot snap the dialog back open. */
  private def closeSheet(): Unit =
    choose(tracker.selection.copy(room = None))

  private def onHashChange(): Unit =
    if isRunning then
      tracker.select(PanelHash.read(dom.window.location.hash), feed.state.rooms) match
        case SelectOutcome.Unchanged                                => ()
        case SelectOutcome.Retried | SelectOutcome.SelectionChanged => paintSheetSlot()

  private def choose(selection: DashSelection): Unit =
    if isRunning then
      tracker.select(selection, feed.state.rooms) match
        case SelectOutcome.Unchanged => ()
        case SelectOutcome.Retried   => paintSheetSlot()
        case SelectOutcome.SelectionChanged =>
          dom.window.history.replaceState(js.Object(), "", PanelHash.write(selection))
          paintSheetSlot()

  private def onFeedChange(state: FeedState): Unit =
    if isRunning then
      tracker.onFeed(state)
      paint()

  private def paint(): Unit =
    if isRunning then
      val state = feed.state
      shell.paintFrame(state)
      Html.replace(shell.rooms, state.cards.map(card => RoomCard.button(card, () => pick(card.room.id)))*)
      paintSheetSlot()

  private def paintSheetSlot(): Unit =
    page.state match
      case PageState.Stopped => ()
      case PageState.Running(paintedChart, _) =>
        val state = feed.state
        tracker.openRoom(state.rooms) match
          case Some(room) => paintSheet(state, room, paintedChart)
          case None =>
            updateRunning(_.copy(paintedChart = None))
            if sheet.dialog.open then closeDialogProgrammatically()
            else updateRunning(_.copy(dialogOpen = false))

  private def closeDialogProgrammatically(): Unit =
    updateRunning(_.copy(dialogOpen = false))
    try sheet.dialog.close()
    catch
      case NonFatal(error) =>
        updateRunning(_.copy(dialogOpen = sheet.dialog.open))
        throw error

  private def pick(id: RoomId): Unit = choose(tracker.selection.copy(room = Some(id)))

  private def paintSheet(state: FeedState, room: Room, paintedChart: Option[ChartSnapshot]): Unit =
    val snapshot = tracker.snapshot
    val accent = state.accentOf(room.id)
    sheet.dialog.setAttribute("style", s"--accent: $accent")
    Html.replace(sheet.live, DetailView.live(room, state.nowMillis, () => closeSheet())*)
    if !paintedChart.contains(snapshot) then
      Html.replace(sheet.chart, DetailView.chart(snapshot, state.nowMillis, chartActions)*)
      updateRunning(_.copy(paintedChart = Some(snapshot)))
    if !sheet.dialog.open then sheet.dialog.showModal()
    updateRunning(_.copy(dialogOpen = true))

private[panel] object DashPage:
  private enum PageState:
    case Stopped
    case Running(paintedChart: Option[ChartSnapshot], dialogOpen: Boolean)

  private[panel] final case class DialogBox(left: Double, right: Double, top: Double, bottom: Double):
    def contains(x: Double, y: Double): Boolean =
      x >= left && x <= right && y >= top && y <= bottom

  /** True only for pointer clicks whose coordinates fall strictly outside the dialog border box. */
  private[panel] def isOutsideDialog(detail: Double, clientX: Double, clientY: Double, box: DialogBox): Boolean =
    detail != 0d && !box.contains(clientX, clientY)
