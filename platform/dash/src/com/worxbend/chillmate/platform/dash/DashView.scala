package com.worxbend.chillmate.platform.dash

enum DashView:
  case Loading
  case Empty
  case Failed(failure: DashFailure)
  case Ready(hubs: Vector[HubCard], hasMore: Boolean)

object DashView:
  def fromDefect(error: Throwable): DashView =
    val kind = Option(error.getClass.getSimpleName).filter(_.nonEmpty).getOrElse(error.getClass.getName)
    DashView.Failed(DashFailure.Defect(kind))
