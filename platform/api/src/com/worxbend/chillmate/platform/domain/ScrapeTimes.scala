package com.worxbend.chillmate.platform.domain

import java.time.Instant

final case class ScrapeTimes(started: Instant, finished: Instant, observed: Instant)
