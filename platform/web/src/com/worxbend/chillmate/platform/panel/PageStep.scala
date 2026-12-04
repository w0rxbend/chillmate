package com.worxbend.chillmate.platform.panel

/** Which page a list request asks for. First replaces the rows. After appends to them. */
private[panel] enum PageStep:
  case First
  case After(pageToken: String)

  def token: Option[String] =
    this match
      case First            => None
      case After(pageToken) => Some(pageToken)
