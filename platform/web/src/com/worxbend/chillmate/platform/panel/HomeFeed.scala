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
  * Trends are heavier, so they reload on every TrendEvery-th refresh, or when a room has none.
  */
private[panel] final class HomeFeed(onChange: FeedState => Unit)(using ExecutionContext):
  private val RefreshMillis: Double = 60000d
  private val TickMillis: Double = 15000d
  private val TrendEvery: Int = 5

  private val store = Store(FeedState(Vector.empty, Map.empty, LoadStatus.Loading, None, js.Date.now()))
  private val refreshes = Store(0)

  def state: FeedState = store.state

  def start(): Unit =
    refresh()
    dom.window.setInterval(() => refresh(), RefreshMillis)
    dom.window.setInterval(() => change(_.copy(nowMillis = js.Date.now())), TickMillis)
    ()

  private def refresh(): Unit =
    val withTrends = refreshes.state % TrendEvery == 0
    refreshes.update(_ + 1)
    HomeLoad.rooms().foreach {
      case Left(failure) => change(_.copy(status = LoadStatus.Failed(failure), nowMillis = js.Date.now()))
      case Right(rooms) =>
        val now = js.Date.now()
        change(_.copy(rooms = rooms, status = LoadStatus.Ready, loadedAtMillis = Some(now), nowMillis = now))
        val due = if withTrends then rooms else rooms.filterNot(room => state.trends.contains(room.id))
        loadTrends(due, now)
    }

  /** A room whose trend fails keeps the trend it had. */
  private def loadTrends(rooms: Vector[Room], nowMillis: Double): Unit =
    val loads = rooms.map { room =>
      HomeLoad.history(room, Gauge.Temperature, Window.Day, nowMillis).map(result => result.toOption.map(room.id -> _))
    }
    Future.sequence(loads).foreach(found => change(feed => feed.copy(trends = feed.trends ++ found.flatten)))

  private def change(step: FeedState => FeedState): Unit =
    store.update(step)
    onChange(store.state)
