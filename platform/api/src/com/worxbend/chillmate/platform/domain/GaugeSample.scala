package com.worxbend.chillmate.platform.domain

final case class GaugeSample(metric: String, displayName: String, mac: String, value: Double):
  require(value.isFinite, "Sample value must be finite.")
