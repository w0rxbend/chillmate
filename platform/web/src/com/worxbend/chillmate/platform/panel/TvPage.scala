package com.worxbend.chillmate.platform.panel

import scala.concurrent.ExecutionContext
import scala.concurrent.Future

/** The view-only TV page: clock, home summary, and one panel per room. Nothing on it takes input. */
private[panel] final class TvPage(
    shell: PageShell,
    rooms: Option[() => Future[Either[LoadFailure, Vector[Room]]]] = None,
    history: Option[(Room, Gauge, Window, Double) => Future[Either[LoadFailure, Vector[Point]]]] = None,
)(using ExecutionContext):
  private val feed = HomeFeed(paint, rooms = rooms, history = history)

  def start(): Unit = feed.start()

  def stop(): Unit = feed.stop()

  private def paint(state: FeedState): Unit =
    shell.paintFrame(state)
    shell.rooms.setAttribute("data-count", state.rooms.length.toString)
    Html.replace(shell.rooms, state.cards.map(RoomCard.panel)*)
