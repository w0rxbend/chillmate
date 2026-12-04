package com.worxbend.chillmate.platform.dash

/** Why the dashboard has no hubs to show. DashText owns the sentence for each case. */
enum DashFailure:
  case Unreachable
  case Rejected
  case BadOrigin
  case Problem(detail: String)
  case Status(code: Int)
  case Defect(kind: String)
