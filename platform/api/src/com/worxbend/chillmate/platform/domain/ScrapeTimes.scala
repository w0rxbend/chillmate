package com.worxbend.chillmate.platform.domain

import java.time.Instant

final case class ScrapeTimes(started: Instant, finished: Instant, observed: Instant):
  require(started != null && finished != null && observed != null, "ScrapeTimes timestamps must not be null.")
  require(
    !finished.isBefore(started),
    s"ScrapeTimes finished ($finished) must not precede started ($started).",
  )
