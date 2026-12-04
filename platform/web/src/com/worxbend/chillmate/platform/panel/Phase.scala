package com.worxbend.chillmate.platform.panel

private[panel] enum Phase:
  case Loading
  case Ready
  case Failed(status: Option[Int])

  def isLoading: Boolean =
    this match
      case Loading   => true
      case Ready     => false
      case Failed(_) => false

  def isFailed: Boolean =
    this match
      case Loading   => false
      case Ready     => false
      case Failed(_) => true
