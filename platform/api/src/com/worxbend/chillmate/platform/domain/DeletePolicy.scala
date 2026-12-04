package com.worxbend.chillmate.platform.domain

enum DeletePolicy:
  /** Refuse to delete a hub that still has sensors, samples, or scrapes. */
  case KeepChildren
  /** Delete the hub and everything under it. */
  case Cascade
