package com.worxbend.chillmate.platform.panel

import scala.annotation.tailrec
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.util.Failure
import scala.util.Success
import scala.util.control.NonFatal

private[panel] type RoomsLoader = () => Future[Either[LoadFailure, Vector[Room]]]
private[panel] type HistoryLoader = (Room, Gauge, Window, Double) => Future[Either[LoadFailure, Vector[Point]]]

/** Reads every room on every hub, and the history of one gauge of one room. */
private[panel] object HomeLoad:
  /** Rooms sorted by hub, then sensor id, so each keeps its place and colour between refreshes. */
  def rooms()(using ExecutionContext): Future[Either[LoadFailure, Vector[Room]]] =
    roomsWith(
      () => PanelClient.all[HubRow, HubPage](PanelPaths.hubs),
      hub => PanelClient.all[SensorRow, SensorPage](PanelPaths.sensors(hub, _)),
    )

  private[panel] def roomsWith(
      fetchHubs: () => Future[Either[LoadFailure, Vector[HubRow]]],
      fetchSensors: String => Future[Either[LoadFailure, Vector[SensorRow]]],
  )(using ExecutionContext): Future[Either[LoadFailure, Vector[Room]]] =
    fetchHubs().flatMap {
      case Left(failure) => Future.successful(Left(failure))
      case Right(hubs) =>
        Future
          .sequence(hubs.map(hub => roomsOf(hub.name, fetchSensors)))
          .map(outcomes => sequence(outcomes).map(_.flatten.sortBy(room => (room.hub, room.id))))
    }

  def history(room: Room, gauge: Gauge, window: Window, nowMillis: Double)(using
      ExecutionContext
  ): Future[Either[LoadFailure, Vector[Point]]] =
    historyWith(room, gauge, window, nowMillis)(query =>
      PanelClient.all[SampleRow, SamplePage](PanelPaths.samples(query, _))
    )

  private[panel] def historyWith(room: Room, gauge: Gauge, window: Window, nowMillis: Double)(
      fetchSamples: SampleQuery => Future[Either[LoadFailure, Vector[SampleRow]]]
  )(using ExecutionContext): Future[Either[LoadFailure, Vector[Point]]] =
    val query = SampleQuery(room.hub, room.id, gauge, PanelClock.bounds(window, nowMillis))
    fetchSamples(query).map(_.map(Series.of))

  /** Evaluates and settles a loader Future, mapping non-fatal sync or async failures to Left(LoadFailure(None)). */
  def onResult[A](future: => Future[Either[LoadFailure, A]])(
      callback: Either[LoadFailure, A] => Unit
  )(using ExecutionContext): Unit =
    val settled =
      try future
      catch case NonFatal(err) => Future.failed(err)
    settled.onComplete {
      case Success(outcome)     => callback(outcome)
      case Failure(NonFatal(_)) => callback(Left(LoadFailure(None)))
      case Failure(_)           => ()
    }

  private def roomsOf(
      hub: String,
      fetchSensors: String => Future[Either[LoadFailure, Vector[SensorRow]]],
  )(using ExecutionContext): Future[Either[LoadFailure, Vector[Room]]] =
    fetchSensors(hub).map(_.map(_.map(Room.fromWire(hub, _))))

  /** The first failure, or every value. */
  private def sequence[A](outcomes: Vector[Either[LoadFailure, A]]): Either[LoadFailure, Vector[A]] =
    val collected = Vector.newBuilder[A]

    @tailrec
    def loop(index: Int): Either[LoadFailure, Vector[A]] =
      if index >= outcomes.length then Right(collected.result())
      else
        outcomes(index) match
          case Left(failure) => Left(failure)
          case Right(found)  =>
            collected += found
            loop(index + 1)

    loop(0)
