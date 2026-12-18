package com.worxbend.chillmate.platform.android.core

/** Where the rooms load stands. A failed refresh keeps the rows the last good load gave. */
enum LoadStatus:
  case Loading
  case Ready
  case Failed(failure: LoadFailure)

/** Every room, each room's last day of temperature, and how the last load went. */
final case class FeedState(
    rooms: Vector[Room],
    trends: Map[RoomId, Vector[Point]],
    status: LoadStatus,
    loadedAtMillis: Option[Long],
    refreshing: Boolean,
):
  def room(id: RoomId): Option[Room] = rooms.find(_.id == id)

  /** Colour follows the room's place in the sorted list, so it stays put between refreshes. */
  def accent(id: RoomId): Int = Palette.accent(rooms.indexWhere(_.id == id))

/** The rooms feed as values: what a refresh starts, and what each reply changes.
  * generation goes up on reset, so a reply for an old server address is dropped.
  * trendsAtMillis is when every trend was last asked for. attemptedAtMillis is when the last load
  * started, good or not: the minute timer counts from it. pendingTrends are the rooms whose trend
  * is queued or loading, so a slow server never gets the same trend asked for twice.
  */
final case class FeedModel(
    state: FeedState,
    generation: Long,
    trendsAtMillis: Option[Long],
    attemptedAtMillis: Option[Long],
    pendingTrends: Set[RoomId],
):
  /** None while a load is already running. Otherwise the model and the generation to answer with. */
  def beginRefresh(nowMillis: Long): Option[(FeedModel, Long)] =
    Option.when(!state.refreshing)(
      (copy(state = state.copy(refreshing = true), attemptedAtMillis = Some(nowMillis)), generation)
    )

  /** Applies a rooms reply. Returns the rooms whose 24-hour trend should load next: all of them
    * when they were last all asked for TrendMillis ago or more, otherwise only those without one.
    * Time, not a count of loads, so a screen back from the background gets fresh trends at once.
    * A room whose trend is still queued or loading is left out: that load reads the server when it runs.
    */
  def finishRooms(gen: Long, outcome: Either[LoadFailure, Vector[Room]], nowMillis: Long): (FeedModel, Vector[Room]) =
    if gen != generation then (this, Vector.empty)
    else
      outcome match
        case Left(failure) =>
          (copy(state = state.copy(status = LoadStatus.Failed(failure), refreshing = false)), Vector.empty)
        case Right(rooms) =>
          val ids = rooms.iterator.map(_.id).toSet
          val trends = state.trends.filter((id, _) => ids.contains(id))
          val all = trendsAtMillis.forall(at => nowMillis - at >= FeedModel.TrendMillis || nowMillis < at)
          val wanted = if all then rooms else rooms.filterNot(r => trends.contains(r.id))
          val due = wanted.filterNot(r => pendingTrends.contains(r.id))
          val next = FeedState(rooms, trends, LoadStatus.Ready, Some(nowMillis), refreshing = false)
          val trendsAt = if all then Some(nowMillis) else trendsAtMillis
          (copy(state = next, trendsAtMillis = trendsAt, pendingTrends = pendingTrends ++ due.map(_.id)), due)

  /** Every reply ends the room's pending load, so a failed trend is asked for again next minute.
    * A room whose trend fails keeps the trend it had.
    */
  def finishTrend(gen: Long, id: RoomId, outcome: Either[LoadFailure, Vector[Point]]): FeedModel =
    if gen != generation then this
    else
      val done = copy(pendingTrends = pendingTrends - id)
      outcome match
        case Right(points) if state.room(id).isDefined =>
          done.copy(state = state.copy(trends = state.trends.updated(id, points)))
        case _ => done

  /** Forgets everything, for a new server address. */
  def reset: FeedModel = FeedModel(FeedModel.Empty, generation + 1, None, None, Set.empty)

  /** True when no load started in the last RefreshMillis, or the clock went back. A failed load counts,
    * so a screen that rotates or comes back while the server is down does not ask again at once.
    */
  def isDue(nowMillis: Long): Boolean =
    attemptedAtMillis.forall(at => nowMillis - at >= FeedModel.RefreshMillis || nowMillis < at)

  /** How long until the next load is due: the rest of the minute since the last one started, 0 when due. */
  def refreshDelay(nowMillis: Long): Long =
    if isDue(nowMillis) then 0L else attemptedAtMillis.fold(0L)(at => at + FeedModel.RefreshMillis - nowMillis)

object FeedModel:
  val RefreshMillis: Long = 60000L
  val TickMillis: Long = 15000L

  /** Five refreshes, as on the web panel, which reloads trends on every 5th refresh. */
  val TrendMillis: Long = 5L * RefreshMillis

  val Empty: FeedState = FeedState(Vector.empty, Map.empty, LoadStatus.Loading, None, refreshing = false)

  val Initial: FeedModel = FeedModel(Empty, 0L, None, None, Set.empty)
