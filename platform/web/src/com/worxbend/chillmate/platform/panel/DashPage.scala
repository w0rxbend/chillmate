package com.worxbend.chillmate.platform.panel

import org.scalajs.dom
import scala.concurrent.ExecutionContext
import scala.scalajs.js

/** The open sheet's chart: its points, how their load went, and whether it was sent. */
private[panel] final case class SheetState(
    selection: DashSelection,
    points: Vector[Point],
    status: LoadStatus,
    requested: Boolean,
)

private[panel] object SheetState:
  /** A fresh sheet for selection, with nothing loaded or sent yet. */
  def fresh(selection: DashSelection): SheetState = SheetState(selection, Vector.empty, LoadStatus.Loading, false)

/** The dialog and its two slots: live holds the header and rings, chart the controls and chart. */
private[panel] final case class SheetSlots(dialog: dom.html.Dialog, live: dom.Element, chart: dom.Element)

/** The interactive page: room cards that open a sheet with rings and a chart.
  * The open room, gauge, and window live in the location hash, so a link reopens the same sheet.
  * The chart slot repaints only when its state changes, so a refresh keeps hover and the table open.
  */
private[panel] final class DashPage(shell: PageShell, sheet: SheetSlots)(using ExecutionContext):
  private val sheetStore = Store(SheetState.fresh(PanelHash.read(dom.window.location.hash)))
  private val paintedChart = Store(Option.empty[SheetState])
  private val feed = HomeFeed(_ => paint())
  private val actions = DetailActions(
    gauge => choose(sheetStore.state.selection.copy(gauge = gauge)),
    window => choose(sheetStore.state.selection.copy(window = window)),
    () => sheet.dialog.close(),
  )

  def start(): Unit =
    sheet.dialog.addEventListener("close", (_: dom.Event) => choose(sheetStore.state.selection.copy(room = None)))
    sheet.dialog.addEventListener("click", (event: dom.MouseEvent) => closeOnBackdrop(event))
    feed.start()

  /** A click on the dialog itself, not its content, landed on the backdrop. */
  private def closeOnBackdrop(event: dom.MouseEvent): Unit =
    if event.target == sheet.dialog then sheet.dialog.close()

  private def choose(selection: DashSelection): Unit =
    if selection != sheetStore.state.selection then
      sheetStore.update(_ => SheetState.fresh(selection))
      dom.window.history.replaceState(js.Object(), "", PanelHash.write(selection))
      paint()

  /** Sends the chart request once the open room is known. A reply for a closed selection is dropped. */
  private def loadSheet(room: Room): Unit =
    val selection = sheetStore.state.selection
    sheetStore.update(_.copy(requested = true))
    HomeLoad.history(room, selection.gauge, selection.window, js.Date.now()).foreach { result =>
      if sheetStore.state.selection == selection then
        val status = result.fold(LoadStatus.Failed(_), _ => LoadStatus.Ready)
        sheetStore.update(_.copy(points = result.getOrElse(Vector.empty), status = status))
        paint()
    }

  private def openRoom(rooms: Vector[Room]): Option[Room] =
    sheetStore.state.selection.room.flatMap(id => rooms.find(_.id == id))

  private def paint(): Unit =
    val state = feed.state
    shell.paintFrame(state)
    Html.replace(shell.rooms, state.cards.map(card => RoomCard.button(card, () => pick(card.room.id)))*)
    openRoom(state.rooms) match
      case Some(room) => paintSheet(state, room)
      case None       => if sheet.dialog.open then sheet.dialog.close()

  private def pick(id: RoomId): Unit = choose(sheetStore.state.selection.copy(room = Some(id)))

  private def paintSheet(state: FeedState, room: Room): Unit =
    if !sheetStore.state.requested then loadSheet(room)
    val current = sheetStore.state
    val accent = state.accentOf(room.id)
    val data = DetailData(room, accent, current.selection, current.points, current.status, state.nowMillis)
    sheet.dialog.setAttribute("style", s"--accent: ${data.accent}")
    Html.replace(sheet.live, DetailView.live(data, actions)*)
    if !paintedChart.state.contains(current) then
      Html.replace(sheet.chart, DetailView.chart(data, actions)*)
      paintedChart.update(_ => Some(current))
    if !sheet.dialog.open then sheet.dialog.showModal()
