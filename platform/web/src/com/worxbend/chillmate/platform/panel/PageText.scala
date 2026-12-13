package com.worxbend.chillmate.platform.panel

import scala.scalajs.js

/** The status line both pages show under the header. Empty when all is well. */
private[panel] object PageText:
  def status(feed: FeedState): String =
    feed.status match
      case LoadStatus.Failed(failure) =>
        feed.loadedAtMillis match
          case None =>
            s"The rooms did not load${httpSuffix(failure)}. Check that the API is running. The page retries every minute."
          case Some(loadedAt) =>
            val shown = DisplayText.clock(new js.Date(loadedAt))
            s"The last refresh failed${httpSuffix(failure)}. Showing readings from $shown."
      case LoadStatus.Loading if feed.loadedAtMillis.isEmpty => "Loading the rooms."
      case LoadStatus.Loading | LoadStatus.Ready =>
        if feed.rooms.isEmpty then
          "No sensors yet. Register a hub, and its sensors appear here after the next scrape."
        else ""

  def httpSuffix(failure: LoadFailure): String = failure.status.fold("")(code => s", HTTP $code")
