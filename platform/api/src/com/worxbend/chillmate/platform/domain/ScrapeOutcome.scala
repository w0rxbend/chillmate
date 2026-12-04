package com.worxbend.chillmate.platform.domain

enum ScrapeOutcome:
  /** The hub answered 200 and every sample was stored. */
  case Succeeded(sensorCount: Int, sampleCount: Int)
  case Failed(failure: ScrapeFailure, upstreamStatus: Option[Int])

object ScrapeOutcome:
  val UpstreamOk: Int = 200
