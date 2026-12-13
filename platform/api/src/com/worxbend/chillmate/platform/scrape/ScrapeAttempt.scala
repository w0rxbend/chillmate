package com.worxbend.chillmate.platform.scrape

import com.worxbend.chillmate.platform.domain.ScrapeRecord

enum ScrapeAttempt:
  case Stored(record: ScrapeRecord)
  case Shed
  case Open
  case MissingHub
