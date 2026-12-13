package com.worxbend.chillmate.platform.panel

import org.scalajs.dom
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.scalajs.js
import scala.util.Failure
import scala.util.Success
import scala.util.control.NonFatal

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
    rooms.iterator.zipWithIndex
      .map { (room, index) =>
        CardData(room, DisplayText.accent(index), trends.getOrElse(room.id, Vector.empty), nowMillis)
      }
      .toVector

  def summary: HomeSummary = HomeSummary.of(rooms, nowMillis)

  def accentOf(id: RoomId): String = DisplayText.accent(rooms.indexWhere(_.id == id))

/** Injectable I/O and timer callbacks for HomeFeed, defaulting to live API and browser timers. */
private[panel] final case class FeedRuntime(
    rooms: Option[() => Future[Either[LoadFailure, Vector[Room]]]] = None,
    history: Option[(Room, Gauge, Window, Double) => Future[Either[LoadFailure, Vector[Point]]]] = None,
    clock: () => Double = () => js.Date.now(),
    setInterval: (() => Unit, Double) => Int = (fn, ms) => dom.window.setInterval(fn, ms),
    clearInterval: Int => Unit = id => dom.window.clearInterval(id),
)

/** Loads the rooms on a timer and calls onChange after each change, and on each clock tick.
  * Trends are heavier, so they reload on every TrendEvery-th successful refresh, or when a room has none.
  */
private[panel] final class HomeFeed(
    onChange: FeedState => Unit,
    runtime: FeedRuntime,
)(using ExecutionContext):
  private final case class TimerIds(refresh: Int, tick: Int)

  private val fetchRooms = runtime.rooms.getOrElse(() => HomeLoad.rooms())
  private val fetchHistory =
    runtime.history.getOrElse((room, gauge, window, now) => HomeLoad.history(room, gauge, window, now))

  private val store = Store(FeedState(Vector.empty, Map.empty, LoadStatus.Loading, None, runtime.clock()))
  private val refreshes = Store(0)
  private val roomGeneration = Store(0L)
  private val nextTrendGen = Store(0L)
  private val roomTrendGen = Store(Map.empty[RoomId, Long])
  private val stopEpoch = Store(0L)
  private val timers = Store(Option.empty[TimerIds])

  def state: FeedState = store.state

  def start(): Unit =
    if timers.state.isEmpty then
      val refreshId = runtime.setInterval(() => refresh(), HomeFeed.RefreshMillis)
      val tickId = runtime.setInterval(() => change(_.copy(nowMillis = runtime.clock())), HomeFeed.TickMillis)
      timers.update(_ => Some(TimerIds(refreshId, tickId)))
      refresh()

  def stop(): Unit =
    timers.state.foreach { ids =>
      runtime.clearInterval(ids.refresh)
      runtime.clearInterval(ids.tick)
      timers.update(_ => None)
    }
    roomGeneration.update(_ + 1L)
    stopEpoch.update(_ + 1L)
    roomTrendGen.update(_ => Map.empty)

  private[panel] def refresh(): Unit =
    roomGeneration.update(_ + 1L)
    val requestGen = roomGeneration.state
    fetchRooms().onComplete {
      case Success(result)      => finishRefresh(requestGen, result)
      case Failure(NonFatal(_)) => finishRefresh(requestGen, Left(LoadFailure(None)))
      case Failure(_)           => ()
    }

  private def finishRefresh(requestGen: Long, result: Either[LoadFailure, Vector[Room]]): Unit =
    if roomGeneration.state == requestGen then
      result match
        case Left(failure)      => change(_.copy(status = LoadStatus.Failed(failure), nowMillis = runtime.clock()))
        case Right(loadedRooms) => applyLoadedRooms(requestGen, loadedRooms)

  private def applyLoadedRooms(requestGen: Long, loadedRooms: Vector[Room]): Unit =
    val withTrends = refreshes.state % HomeFeed.TrendEvery == 0
    refreshes.update(_ + 1)
    val activeIds = loadedRooms.iterator.map(_.id).toSet
    val now = runtime.clock()
    roomTrendGen.update(_.view.filterKeys(activeIds.contains).toMap)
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
    if due.nonEmpty && roomGeneration.state == requestGen then loadTrends(due, now)

  /** A room whose trend fails keeps the trend it had. */
  private def loadTrends(dueRooms: Vector[Room], nowMillis: Double): Unit =
    nextTrendGen.update(_ + 1L)
    val requestGen = nextTrendGen.state
    val requestEpoch = stopEpoch.state
    roomTrendGen.update(_ ++ dueRooms.iterator.map(_.id -> requestGen))
    val loads = dueRooms.map { room =>
      fetchHistory(room, Gauge.Temperature, Window.Day, nowMillis)
        .map(result => result.toOption.map(room.id -> _))
        .recover { case NonFatal(_) => None }
    }
    Future.sequence(loads).onComplete {
      case Success(found) =>
        if stopEpoch.state == requestEpoch then
          val activeIds = state.rooms.iterator.map(_.id).toSet
          val latestGens = roomTrendGen.state
          val activeUpdates = found.iterator.flatten
            .filter { (id, _) =>
              activeIds.contains(id) && latestGens.get(id).contains(requestGen)
            }
            .toVector
          if activeUpdates.nonEmpty then change(feed => feed.copy(trends = feed.trends ++ activeUpdates))
      case Failure(_) => ()
    }

  private def change(step: FeedState => FeedState): Unit =
    store.update(step)
    onChange(store.state)

private[panel] object HomeFeed:
  val RefreshMillis: Double = 60000d
  val TickMillis: Double = 15000d
  val TrendEvery: Int = 5

  def apply(onChange: FeedState => Unit, runtime: FeedRuntime)(using ExecutionContext): HomeFeed =
    new HomeFeed(onChange, runtime)

  def apply(
      onChange: FeedState => Unit,
      rooms: Option[() => Future[Either[LoadFailure, Vector[Room]]]] = None,
      history: Option[(Room, Gauge, Window, Double) => Future[Either[LoadFailure, Vector[Point]]]] = None,
      clock: () => Double = () => js.Date.now(),
      setInterval: (() => Unit, Double) => Int = (fn, ms) => dom.window.setInterval(fn, ms),
      clearInterval: Int => Unit = id => dom.window.clearInterval(id),
  )(using ExecutionContext): HomeFeed =
    new HomeFeed(onChange, FeedRuntime(rooms, history, clock, setInterval, clearInterval))
