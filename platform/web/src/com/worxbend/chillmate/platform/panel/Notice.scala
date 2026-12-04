package com.worxbend.chillmate.platform.panel

/** What the status line of a section says. */
private[panel] enum Notice:
  case Silent
  case Note(message: String)
  case Fault(message: String)
