package com.worxbend.chillmate.platform.scrape

/** Outcome of one idempotent GET /metrics. Failures stay values so one hub cannot cancel the others. */
enum HubFetch:
  case Text(body: String)
  case Shed
  case Open
  case Unavailable
  case Status(code: Int)
  case Invalid
