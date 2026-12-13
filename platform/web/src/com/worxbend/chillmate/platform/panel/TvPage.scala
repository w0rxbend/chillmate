package com.worxbend.chillmate.platform.panel

import scala.concurrent.ExecutionContext
import scala.scalajs.js

/** The view-only TV page: clock, home summary, and one panel per room. Nothing on it takes input. */
private[panel] final class TvPage(
    shell: PageShell,
    rooms: Option[RoomsLoader] = None,
    history: Option[HistoryLoader] = None,
    clock: () => Double = () => js.Date.now(),
)(using ExecutionContext):
  private val feed = HomeFeed(paint, FeedRuntime(rooms = rooms, history = history, clock = clock))

  def start(): Unit = feed.start()

  def stop(): Unit = feed.stop()

  private def paint(state: FeedState): Unit =
    shell.paintFrame(state)
    shell.rooms.setAttribute("data-count", state.rooms.length.toString)
    Html.replace(shell.rooms, state.cards.map(RoomCard.panel)*)
