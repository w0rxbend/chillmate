package com.worxbend.chillmate.platform.dash

enum DashView:
  case Loading
  case Empty
  case Failed(failure: DashFailure)
  case Ready(hubs: Vector[HubCard], hasMore: Boolean)
