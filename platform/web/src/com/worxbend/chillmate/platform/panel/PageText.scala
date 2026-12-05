package com.worxbend.chillmate.platform.panel

import scala.scalajs.js

/** The status line both pages show under the header. Empty when all is well. */
private[panel] object PageText:
  def status(feed: FeedState): String =
    (feed.status, feed.loadedAtMillis) match
      case (LoadStatus.Loading, None) => "Loading the rooms."
      case (LoadStatus.Failed(failure), None) =>
        s"The rooms did not load${httpCode(failure)}. Check that the API is running. The page retries every minute."
      case (LoadStatus.Failed(failure), Some(loadedAt)) =>
        val shown = DisplayText.clock(new js.Date(loadedAt))
        s"The last refresh failed${httpCode(failure)}. Showing readings from $shown."
      case _ if feed.rooms.isEmpty =>
        "No sensors yet. Register a hub, and its sensors appear here after the next scrape."
      case _                       => ""

  private def httpCode(failure: LoadFailure): String = failure.status.fold("")(code => s", HTTP $code")
