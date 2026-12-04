package com.worxbend.chillmate.platform.panel

import scala.scalajs.js

private[panel] object PanelClock:
  def bounds(window: Window, nowMillis: Double): Interval =
    Interval(stamp(nowMillis - window.spanMillis), stamp(nowMillis))

  private def stamp(millis: Double): String = new js.Date(millis).toISOString()
