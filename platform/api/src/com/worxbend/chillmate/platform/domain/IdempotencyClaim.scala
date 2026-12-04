package com.worxbend.chillmate.platform.domain

enum IdempotencyClaim:
  case Proceed
  case Replay(status: Int, contentType: Option[String], body: Array[Byte])
  case InFlight
  case Mismatch
