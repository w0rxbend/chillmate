package com.worxbend.chillmate.platform.panel

/** A user action on the page. */
private[panel] enum Intent:
  case PickHub(name: String)
  case PickSensor(name: String)
  case PickWindow(window: Window)
  case PickMetric(metric: String)
  case ReloadHubs
  case ReloadSensors
  case ReloadLatest
  case ReloadSamples
  case MoreHubs(step: PageStep)
  case MoreSensors(step: PageStep)
  case MoreSamples(step: PageStep)
