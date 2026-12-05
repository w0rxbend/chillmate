package com.worxbend.chillmate.platform.panel

import org.scalajs.dom
import scala.scalajs.js

/** The slots in the page markup that both views fill. */
private[panel] final case class PageShell(
    clock: dom.Element,
    day: dom.Element,
    summary: dom.Element,
    status: dom.Element,
    rooms: dom.Element,
):
  /** Repaints the clock, the summary, and the status line. The rooms are the caller's. */
  def paintFrame(feed: FeedState): Unit =
    val now = new js.Date(feed.nowMillis)
    clock.textContent = DisplayText.clock(now)
    day.textContent = DisplayText.day(now)
    Html.replace(summary, SummaryView.render(feed.summary))
    status.textContent = PageText.status(feed)

private[panel] object PageShell:
  /** None when the page lacks a slot, so a broken page does nothing instead of throwing. */
  def find(): Option[PageShell] =
    def slot(id: String): Option[dom.Element] = Option(dom.document.getElementById(id))
    for
      clock <- slot("clock")
      day <- slot("day")
      summary <- slot("summary")
      status <- slot("status")
      rooms <- slot("rooms")
    yield PageShell(clock, day, summary, status, rooms)
