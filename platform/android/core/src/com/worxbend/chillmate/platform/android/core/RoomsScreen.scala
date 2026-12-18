package com.worxbend.chillmate.platform.android.core

import java.time.ZoneId

/** What a button under a message does. */
enum Action:
  case Retry, Settings, AllowLocalNetwork

/** What the rooms screen shows: a message with actions, or the cards with an optional banner. */
enum RoomsScreen:
  case Loading(detail: String)
  case Notice(message: Message, actions: Vector[Action])
  case Cards(banner: Option[String])

object RoomsScreen:
  def of(state: FeedState, base: BaseUrl, zone: ZoneId): RoomsScreen =
    (state.status, state.loadedAtMillis) match
      case (LoadStatus.Failed(failure), None) =>
        RoomsScreen.Notice(StatusText.failure(failure, base), actionsFor(failure))
      case (LoadStatus.Failed(failure), Some(at)) =>
        if state.rooms.isEmpty then RoomsScreen.Notice(StatusText.failure(failure, base), actionsFor(failure))
        else
          val shown = DisplayText.clock(at, zone)
          RoomsScreen.Cards(Some(s"The last refresh failed: ${StatusText.short(failure)}. Showing readings from $shown."))
      case (LoadStatus.Loading, None) => RoomsScreen.Loading(s"Loading the rooms from ${base.value}.")
      case (LoadStatus.Loading | LoadStatus.Ready, _) =>
        if state.rooms.isEmpty then RoomsScreen.Notice(NoSensors, Vector(Action.Retry, Action.Settings))
        else RoomsScreen.Cards(None)

  val NoSensors: Message =
    Message("No sensors yet", "Register a hub, and its sensors appear here after the next scrape.")

  private def actionsFor(failure: LoadFailure): Vector[Action] =
    failure match
      case LoadFailure.NeedsLocalNetwork => Vector(Action.AllowLocalNetwork, Action.Settings)
      case _                             => Vector(Action.Retry, Action.Settings)
