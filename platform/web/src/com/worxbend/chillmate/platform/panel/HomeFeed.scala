package com.worxbend.chillmate.platform.panel

import org.scalajs.dom
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.scalajs.js

/** Every room, each room's last day of temperature, and how the last load went. */
private[panel] final case class FeedState(
    rooms: Vector[Room],
    trends: Map[RoomId, Vector[Point]],
    status: LoadStatus,
    loadedAtMillis: Option[Double],
    nowMillis: Double,
):
  /** Colour follows the room's place in the sorted list, so it stays put between refreshes. */
  def cards: Vector[CardData] =
    rooms.zipWithIndex.map { (room, index) =>
      CardData(room, DisplayText.accent(index), trends.getOrElse(room.id, Vector.empty), nowMillis)
    }

  def summary: HomeSummary = HomeSummary.of(rooms, nowMillis)

  def accentOf(id: RoomId): String = DisplayText.accent(rooms.indexWhere(_.id == id))

/** Loads the rooms on a timer and calls onChange after each change, and on each clock tick.
  * Trends are heavier, so they reload on every TrendEvery-th successful refresh, or when a room has none.
  */
private[panel] final class HomeFeed(
    onChange: FeedState => Unit,
    rooms: Option[() => Future[Either[LoadFailure, Vector[Room]]]] = None,
    history: Option[(Room, Gauge, Window, Double) => Future[Either[LoadFailure, Vector[Point]]]] = None,
    clock: () => Double = () => js.Date.now(),
    setInterval: (() => Unit, Double) => Int = (fn, ms) => dom.window.setInterval(fn, ms),
    clearInterval: Int => Unit = id => dom.window.clearInterval(id),
)(using ExecutionContext):
  private final case class TimerIds(refresh: Int, tick: Int)

  private val RefreshMillis: Double = 60000d
  private val TickMillis: Double = 15000d
  private val TrendEvery: Int = 5

  private val fetchRooms = rooms.getOrElse(() => HomeLoad.rooms())
  private val fetchHistory = history.getOrElse((room, gauge, window, now) => HomeLoad.history(room, gauge, window, now))

  private val store = Store(FeedState(Vector.empty, Map.empty, LoadStatus.Loading, None, clock()))
  private val refreshes = Store(0)
  private val roomGeneration = Store(0L)
  private val trendGeneration = Store(0L)
  private val timers = Store(Option.empty[TimerIds])

  def state: FeedState = store.state

  def start(): Unit =
    if timers.state.isEmpty then
      val refreshId = setInterval(() => refresh(), RefreshMillis)
      val tickId = setInterval(() => change(_.copy(nowMillis = clock())), TickMillis)
      timers.update(_ => Some(TimerIds(refreshId, tickId)))
      refresh()

  def stop(): Unit =
    timers.state.foreach { ids =>
      clearInterval(ids.refresh)
      clearInterval(ids.tick)
      timers.update(_ => None)
    }
    roomGeneration.update(_ + 1L)
    trendGeneration.update(_ + 1L)

  private[panel] def refresh(): Unit =
    roomGeneration.update(_ + 1L)
    val requestGen = roomGeneration.state
    fetchRooms().foreach { result =>
      if roomGeneration.state == requestGen then
        result match
          case Left(failure) =>
            change(_.copy(status = LoadStatus.Failed(failure), nowMillis = clock()))
          case Right(loadedRooms) =>
            val withTrends = refreshes.state % TrendEvery == 0
            refreshes.update(_ + 1)
            val activeIds = loadedRooms.map(_.id).toSet
            val now = clock()
            change { feed =>
              feed.copy(
                rooms = loadedRooms,
                trends = feed.trends.view.filterKeys(activeIds.contains).toMap,
                status = LoadStatus.Ready,
                loadedAtMillis = Some(now),
                nowMillis = now,
              )
            }
            val due = if withTrends then loadedRooms else loadedRooms.filterNot(room => state.trends.contains(room.id))
            if due.nonEmpty then loadTrends(due, now)
    }

  /** A room whose trend fails keeps the trend it had. */
  private def loadTrends(dueRooms: Vector[Room], nowMillis: Double): Unit =
    trendGeneration.update(_ + 1L)
    val requestGen = trendGeneration.state
    val loads = dueRooms.map { room =>
      fetchHistory(room, Gauge.Temperature, Window.Day, nowMillis).map(result => result.toOption.map(room.id -> _))
    }
    Future.sequence(loads).foreach { found =>
      if trendGeneration.state == requestGen then
        val activeIds = state.rooms.map(_.id).toSet
        val activeUpdates = found.flatten.filter((id, _) => activeIds.contains(id))
        if activeUpdates.nonEmpty then change(feed => feed.copy(trends = feed.trends ++ activeUpdates))
    }

  private def change(step: FeedState => FeedState): Unit =
    store.update(step)
    onChange(store.state)
