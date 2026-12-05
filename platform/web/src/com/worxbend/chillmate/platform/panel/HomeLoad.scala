package com.worxbend.chillmate.platform.panel

import scala.concurrent.ExecutionContext
import scala.concurrent.Future

/** Reads every room on every hub, and the history of one gauge of one room. */
private[panel] object HomeLoad:
  /** Rooms sorted by hub, then sensor id, so each keeps its place and colour between refreshes. */
  def rooms()(using ExecutionContext): Future[Either[LoadFailure, Vector[Room]]] =
    PanelClient.all[HubRow, HubPage](PanelPaths.hubs).flatMap {
      case Left(failure) => Future.successful(Left(failure))
      case Right(hubs) =>
        Future
          .sequence(hubs.map(hub => roomsOf(hub.name)))
          .map(results => sequence(results).map(_.flatten.sortBy(room => (room.hub, room.id.value))))
    }

  def history(room: Room, gauge: Gauge, window: Window, nowMillis: Double)(using
      ExecutionContext
  ): Future[Either[LoadFailure, Vector[Point]]] =
    val query = SampleQuery(room.hub, room.id.value, gauge.metric, PanelClock.bounds(window, nowMillis))
    PanelClient.all[SampleRow, SamplePage](PanelPaths.samples(query, _)).map(_.map(Series.of))

  private def roomsOf(hub: String)(using ExecutionContext): Future[Either[LoadFailure, Vector[Room]]] =
    PanelClient.all[SensorRow, SensorPage](PanelPaths.sensors(hub, _)).map(_.map(_.map(Room.fromWire(hub, _))))

  /** The first failure, or every value. */
  private def sequence[A](results: Vector[Either[LoadFailure, A]]): Either[LoadFailure, Vector[A]] =
    results.collectFirst { case Left(failure) => failure }.toLeft(results.collect { case Right(value) => value })
