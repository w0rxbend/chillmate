package com.worxbend.chillmate.platform.panel

/** The room whose sheet is open, and what its chart shows. It lives in the location hash. */
private[panel] final case class DashSelection(room: Option[RoomId], gauge: Gauge, window: Window)

/** Where a load stands. A failed refresh keeps the rows that the last good load gave. */
private[panel] enum LoadStatus:
  case Loading
  case Ready
  case Failed(failure: LoadFailure)
