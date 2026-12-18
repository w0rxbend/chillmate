package com.worxbend.chillmate.platform.android.core

/** Where the settings screen's connection test stands. */
enum ProbeState:
  case Idle
  case Running(url: BaseUrl)
  case Done(url: BaseUrl, outcome: Either[LoadFailure, Directory])

  /** The line under the Test button and its colour. None before a test. */
  def line: Option[(String, Int)] =
    this match
      case Idle                      => None
      case Running(url)              => Some((s"Reading ${url.value} …", Palette.Muted))
      case Done(_, Right(directory)) => Some((StatusText.reached(directory), Palette.Live))
      case Done(url, Left(failure)) =>
        val message = StatusText.failure(failure, url)
        Some((s"${message.title}. ${message.detail}", Palette.Silent))

/** The connection test as values. It lives with the feed, not the screen, so a rotated screen
  * shows the test still running, then its result. requestId goes up with every test, so a late reply is dropped.
  */
final case class ProbeModel(state: ProbeState, requestId: Long):
  /** None while the same address is already being read. A new address replaces a test still running. */
  def begin(url: BaseUrl): Option[(ProbeModel, Long)] =
    state match
      case ProbeState.Running(current) if current == url => None
      case _ =>
        val id = requestId + 1
        Some((ProbeModel(ProbeState.Running(url), id), id))

  def finish(id: Long, outcome: Either[LoadFailure, Directory]): ProbeModel =
    state match
      case ProbeState.Running(url) if id == requestId => copy(state = ProbeState.Done(url, outcome))
      case _                                          => this

  /** Forgets the test and drops a reply still on its way. */
  def clear: ProbeModel = ProbeModel(ProbeState.Idle, requestId + 1)

object ProbeModel:
  val Initial: ProbeModel = ProbeModel(ProbeState.Idle, 0L)
