package com.worxbend.chillmate.platform.parse

import com.worxbend.chillmate.platform.domain.GaugeSample

enum ParseOutcome:
  case Accepted(samples: Vector[GaugeSample])
  case Rejected
