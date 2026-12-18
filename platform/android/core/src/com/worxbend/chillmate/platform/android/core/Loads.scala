package com.worxbend.chillmate.platform.android.core

import scala.annotation.tailrec

/** How many hubs the API lists, and every sensor on them. */
final case class Directory(hubs: Int, rooms: Vector[Room])

/** Every sensor on every hub, and the history of one gauge of one sensor. Blocking: run off the UI thread. */
object Loads:
  /** The most samples one history reads: a week at one sample every 15 s. The stack scrapes every 30 to 60 s. */
  val HistoryMaxRows: Int = 7 * 24 * 60 * 4

  /** Rooms sorted by hub, then sensor name, so each keeps its place and colour between refreshes. */
  def rooms(fetch: Fetch, base: BaseUrl): Either[LoadFailure, Vector[Room]] =
    directory(fetch, base).map(_.rooms)

  def directory(fetch: Fetch, base: BaseUrl): Either[LoadFailure, Directory] =
    for
      hubs <- Paging.all(token => fetch(ApiPaths.hubs(base, token)).flatMap(Wire.hubs))
      rooms <- roomsOf(fetch, base, hubs)
    yield Directory(hubs.length, rooms.sortBy(room => (room.hub, room.id.value)))

  /** One gauge of one sensor over the window that ends at nowMillis, in time order.
    * Samples come oldest first, so the window is read a day at a time, newest day first: a limit then
    * cuts the oldest days, never the latest readings. A day cut short by a limit is dropped unless
    * nothing newer was found, so what is kept has no hole.
    */
  def history(
      fetch: Fetch,
      base: BaseUrl,
      sensor: RoomId,
      gauge: Gauge,
      window: Window,
      nowMillis: Long,
      maxRows: Int = HistoryMaxRows,
  ): Either[LoadFailure, Vector[Point]] =
    @tailrec
    def loop(slices: List[Slice], kept: Vector[Point], rows: Int, pages: Int): Either[LoadFailure, Vector[Point]] =
      slices match
        case slice :: older if rows < maxRows && pages < Paging.MaxPages =>
          val read = Paging.collect(
            token => fetch(ApiPaths.samples(base, sensor, gauge, slice, token)).flatMap(Wire.samples),
            maxRows - rows,
            Paging.MaxPages - pages,
          )
          read match
            case Left(failure) => Left(failure)
            case Right(got) =>
              val points = Series.of(got.rows.filter(_.metric == gauge.metric))
              if got.complete then loop(older, points ++ kept, rows + got.rows.length, pages + got.pages)
              else Right(if kept.isEmpty then points else kept)
        case _ => Right(kept)

    loop(Slice.newestFirst(window, nowMillis).toList, Vector.empty, 0, 0)

  /** The first hub that fails fails the load, as on the web panel. */
  private def roomsOf(fetch: Fetch, base: BaseUrl, hubs: Vector[HubRow]): Either[LoadFailure, Vector[Room]] =
    hubs.foldLeft[Either[LoadFailure, Vector[Room]]](Right(Vector.empty)) { (acc, hub) =>
      acc.flatMap { found =>
        Paging
          .all(token => fetch(ApiPaths.sensors(base, hub.name, token)).flatMap(Wire.sensors))
          .map(rows => found ++ rows.map(Room.fromWire(hub.name, _)))
      }
    }
