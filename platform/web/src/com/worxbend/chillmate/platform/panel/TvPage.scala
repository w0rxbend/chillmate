package com.worxbend.chillmate.platform.panel

import scala.concurrent.ExecutionContext

/** The view-only TV page: clock, home summary, and one panel per room. Nothing on it takes input. */
private[panel] final class TvPage(shell: PageShell)(using ExecutionContext):
  private val feed = HomeFeed(paint)

  def start(): Unit = feed.start()

  private def paint(state: FeedState): Unit =
    shell.paintFrame(state)
    shell.rooms.setAttribute("data-count", state.rooms.length.toString)
    Html.replace(shell.rooms, state.cards.map(RoomCard.panel)*)
